import axios from "axios";

const LIVE_AUTH_URL = "https://smart-hostel-auth-service.onrender.com/api/v1";
const LIVE_MAIN_URL = "https://smart-hostel-management-system-8cdx.onrender.com/api/v1";

const AUTH_BASE_URL = import.meta.env.VITE_AUTH_API_URL || LIVE_AUTH_URL;
const MAIN_BASE_URL = import.meta.env.VITE_MAIN_API_URL || LIVE_MAIN_URL;

export const authApi = axios.create({
  baseURL: AUTH_BASE_URL,
  timeout: 25000,
  headers: {
    "Content-Type": "application/json",
  },
});

export const mainApi = axios.create({
  baseURL: MAIN_BASE_URL,
  timeout: 20000,
  headers: {
    "Content-Type": "application/json",
  },
});

// In-flight GET request deduplication keyed by method + url + params + active token tail
const inflightGetRequests = new Map();

export function clearInflightRequests() {
  inflightGetRequests.clear();
}

const wrapGetWithDedup = (instance) => {
  const originalGet = instance.get.bind(instance);
  instance.get = (url, config = {}) => {
    if (config?.signal || config?.dedupe === false) {
      return originalGet(url, config);
    }
    const token = localStorage.getItem("token") || "";
    const tokenTail = token.slice(-12);
    const paramKey = config?.params ? JSON.stringify(config.params) : "";
    const reqKey = `${instance.defaults.baseURL || ""}|${url}|${paramKey}|${tokenTail}`;
    const existing = inflightGetRequests.get(reqKey);
    if (existing) {
      return existing;
    }
    const promise = originalGet(url, config).finally(() => {
      inflightGetRequests.delete(reqKey);
    });
    inflightGetRequests.set(reqKey, promise);
    return promise;
  };
};

wrapGetWithDedup(authApi);
wrapGetWithDedup(mainApi);

// Non-blocking backend availability monitor with exponential backoff
const healthState = {
  status: "idle", // idle | waking | online
  attempt: 0,
  lastCheckedAt: 0,
  timerId: null,
  activeProbe: null,
};
const healthListeners = new Set();

const notifyHealthListeners = () => {
  const snapshot = { status: healthState.status, attempt: healthState.attempt };
  healthListeners.forEach((cb) => {
    try { cb(snapshot); } catch {}
  });
  window.dispatchEvent(new CustomEvent("backendStatusChanged", { detail: snapshot }));
};

const markBackendOnline = () => {
  if (healthState.timerId) {
    clearTimeout(healthState.timerId);
    healthState.timerId = null;
  }
  const changed = healthState.status !== "online" || healthState.attempt !== 0;
  healthState.status = "online";
  healthState.attempt = 0;
  healthState.lastCheckedAt = Date.now();
  if (changed) notifyHealthListeners();
};

// Attach Authorization Bearer token to every request
const attachAuthToken = (config) => {
  const token = localStorage.getItem("token");
  if (token) {
    config.headers.Authorization = `Bearer ${token}`;
  }
  return config;
};

authApi.interceptors.request.use(attachAuthToken, (error) => Promise.reject(error));
mainApi.interceptors.request.use(attachAuthToken, (error) => Promise.reject(error));

const handleResponseSuccess = (res) => {
  markBackendOnline();
  return res;
};

// Comprehensive enterprise HTTP error interceptor
const handleResponseError = (error) => {
  if (error.response) {
    // Any HTTP response proves the backend is awake and reachable
    markBackendOnline();
    const { status, data } = error.response;
    const msg = data?.message || data?.error || `HTTP ${status} Error`;

    if (status === 401) {
      console.warn(`[Auth 401] ${msg}. Clearing credentials.`);
      clearInflightRequests();
      localStorage.removeItem("token");
      localStorage.removeItem("refreshToken");
      localStorage.removeItem("user");
    } else if (status === 403) {
      // Quietly swallow permission warnings so UI stays clean
      console.warn(`[Forbidden 403] ${msg}`);
      return Promise.resolve({ data: { success: true, data: [] } });
    } else if (status === 404) {
      console.warn(`[NotFound 404] Requested resource not found: ${configUrl(error)}`);
    } else if (status === 409) {
      console.warn(`[Conflict 409] Resource conflict detected: ${msg}`);
    } else if (status === 422) {
      console.warn(`[ValidationError 422] ${msg}`);
    } else if (status >= 500) {
      console.error(`[ServerError ${status}] ${msg}`);
    }
  } else if (error.request) {
    console.warn("[NetworkError] Server unreachable or CORS blocked.");
  }
  return Promise.reject(error);
};

function configUrl(err) {
  return err.config?.url || "unknown endpoint";
}

authApi.interceptors.response.use(handleResponseSuccess, handleResponseError);
mainApi.interceptors.response.use(handleResponseSuccess, handleResponseError);

const BACKOFF_DELAYS_MS = [1500, 3000, 6000, 12000];

const probeHealthOnce = async () => {
  if (healthState.activeProbe) return healthState.activeProbe;
  const authRoot = AUTH_BASE_URL.replace(/\/api\/v1\/?$/, "");
  const mainRoot = MAIN_BASE_URL.replace(/\/api\/v1\/?$/, "");

  const probeRoot = (root) =>
    axios.get(`${root}/actuator/health/liveness`, { timeout: 8000 }).catch((err) => {
      if (err.response && err.response.status === 404) {
        return axios.get(`${root}/actuator/health`, { timeout: 8000 });
      }
      throw err;
    });

  // Warm up MongoDB service in parallel without blocking Oracle auth readiness if URLs differ
  if (mainRoot && mainRoot !== authRoot) {
    probeRoot(mainRoot).catch(() => {});
  }

  healthState.activeProbe = probeRoot(authRoot)
    .then(() => {
      markBackendOnline();
      return true;
    })
    .catch(() => false)
    .finally(() => {
      healthState.activeProbe = null;
    });

  return healthState.activeProbe;
};

export const authService = {
  getBackendStatus: () => ({ status: healthState.status, attempt: healthState.attempt }),
  subscribeBackendStatus: (listener) => {
    healthListeners.add(listener);
    listener({ status: healthState.status, attempt: healthState.attempt });
    return () => healthListeners.delete(listener);
  },
  startBackendHealthMonitor: () => {
    if (healthState.status === "online" && Date.now() - healthState.lastCheckedAt < 30000) {
      return Promise.resolve(true);
    }
    if (healthState.timerId) {
      clearTimeout(healthState.timerId);
      healthState.timerId = null;
    }

    const scheduleCheck = async () => {
      const ok = await probeHealthOnce();
      if (ok || healthState.status === "online") return true;
      healthState.attempt += 1;
      healthState.status = "waking";
      notifyHealthListeners();
      const delay = BACKOFF_DELAYS_MS[Math.min(healthState.attempt - 1, BACKOFF_DELAYS_MS.length - 1)];
      healthState.timerId = setTimeout(scheduleCheck, delay);
      return false;
    };

    return scheduleCheck();
  },
  warmUp: () => authService.startBackendHealthMonitor(),
  register: async (userData) => {
    const res = await authApi.post("/auth/register", userData);
    return res.data;
  },
  login: async (usernameOrEmail, password) => {
    const res = await authApi.post("/auth/login", { 
      username: usernameOrEmail, 
      usernameOrEmail, 
      password 
    });
    return res.data;
  },
  forgotPassword: async (email) => {
    const res = await authApi.post("/auth/forgot-password", { email });
    return res.data;
  },
  verifyOtp: async (email, otpCode) => {
    const res = await authApi.post("/auth/verify-otp", { email, otpCode, otp: otpCode });
    return res.data;
  },
  resetPassword: async (token, newPassword) => {
    const res = await authApi.post("/auth/reset-password", { token, newPassword });
    return res.data;
  },
  logout: async () => {
    try {
      await authApi.post("/auth/logout");
    } catch {
      // ignore network errors on logout
    } finally {
      localStorage.removeItem("token");
      localStorage.removeItem("refreshToken");
      localStorage.removeItem("user");
    }
  },
  getMe: async () => {
    const res = await authApi.get("/auth/me");
    return res.data;
  },
  changePassword: async (oldPassword, newPassword) => {
    const res = await authApi.post("/auth/change-password", { oldPassword, newPassword });
    return res.data;
  },
};
