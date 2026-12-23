import { useEffect, useRef, useState } from "react";
import {
  Activity,
  AlertCircle,
  Droplets,
  GraduationCap,
  Lock,
  Mail,
  Shield,
  UserCheck,
  Utensils,
} from "lucide-react";
import { authService } from "../../services/api";
import { getSanitizedUsername } from "../../utils/userUtils";
import ForgotPasswordModal from "../../components/auth/ForgotPasswordModal";

const DEMO_ACCOUNTS = [
  {
    id: "student",
    label: "Student",
    username: "student",
    email: "student@smart-hostel.com",
    password: "student123",
    icon: GraduationCap,
    colorClass:
      "bg-cyan-50 text-cyan-700 border-cyan-200 hover:bg-cyan-100 hover:border-cyan-300 focus:ring-cyan-400",
    ringClass: "ring-2 ring-cyan-400 bg-cyan-100",
  },
  {
    id: "warden",
    label: "Warden",
    username: "warden",
    email: "warden@smart-hostel.com",
    password: "warden123",
    icon: UserCheck,
    colorClass:
      "bg-blue-50 text-blue-700 border-blue-200 hover:bg-blue-100 hover:border-blue-300 focus:ring-blue-400",
    ringClass: "ring-2 ring-blue-400 bg-blue-100",
  },
  {
    id: "admin",
    label: "Admin",
    username: "admin",
    email: "admin@smart-hostel.com",
    password: "admin123",
    icon: Shield,
    colorClass:
      "bg-violet-50 text-violet-700 border-violet-200 hover:bg-violet-100 hover:border-violet-300 focus:ring-violet-400",
    ringClass: "ring-2 ring-violet-400 bg-violet-100",
  },
];

export default function Login({ onLogin, onRegister }) {
  const [usernameOrEmail, setUsernameOrEmail] = useState("");
  const [password, setPassword] = useState("");
  const [loading, setLoading] = useState(false);
  const [activeDemoRole, setActiveDemoRole] = useState(null);
  const [error, setError] = useState("");
  const [serverWaking, setServerWaking] = useState(false);
  const [isForgotModalOpen, setIsForgotModalOpen] = useState(false);
  const submittingRef = useRef(false);

  // Non-blocking background backend health monitor with exponential backoff
  useEffect(() => {
    const unsubscribe = authService.subscribeBackendStatus(({ status }) => {
      setServerWaking(status === "waking");
    });
    authService.startBackendHealthMonitor();
    return unsubscribe;
  }, []);

  const completeAuthSession = (response, identifier) => {
    const authData = response.data || response;
    const rawRoles = authData.roles || (authData.role ? [authData.role] : []);
    const rawRole = Array.isArray(rawRoles) && rawRoles.length > 0 ? rawRoles[0] : "student";
    const role = String(rawRole).toLowerCase().replace("role_", "");
    const rawUsername = authData.username || (identifier.includes("@") ? identifier.split("@")[0] : identifier);
    const username = getSanitizedUsername(rawUsername, "User");
    const name = getSanitizedUsername(authData.fullName || authData.name || username, username);
    const phone = authData.phone || "";
    const email = authData.email || (identifier.includes("@") ? identifier : "");

    const userPayload = { ...authData, role, fullName: name, name, username, email, phone };

    if (authData.accessToken) {
      localStorage.setItem("token", authData.accessToken);
    }
    if (authData.refreshToken) {
      localStorage.setItem("refreshToken", authData.refreshToken);
    }
    localStorage.setItem("user", JSON.stringify(userPayload));

    onLogin(role, name, authData.accessToken, authData.refreshToken, userPayload);
  };

  const authenticate = async (identifier, secret) => {
    const response = await authService.login(identifier, secret);
    if (response && (response.success || response.data)) {
      completeAuthSession(response, identifier);
      return true;
    }
    setError(response?.message || "Invalid credentials. Please verify your username/email and password.");
    return false;
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    if (loading || submittingRef.current) return;
    setError("");
    if (!usernameOrEmail.trim() || !password) {
      setError("Please enter both username/email and password.");
      return;
    }
    submittingRef.current = true;
    setLoading(true);
    setActiveDemoRole(null);

    try {
      await authenticate(usernameOrEmail.trim(), password);
    } catch (err) {
      if (!err.response || err.code === "ECONNABORTED") {
        authService.startBackendHealthMonitor();
      }
      const msg =
        err.response?.data?.message ||
        err.response?.data?.errors?.[0] ||
        (!err.response
          ? "Backend server is waking up. It will be ready in a few seconds — click Sign In again once ready."
          : "Invalid username/email or password.");
      setError(msg);
    } finally {
      submittingRef.current = false;
      setLoading(false);
    }
  };

  const handleDemoLogin = async (account) => {
    if (loading || submittingRef.current) return;
    submittingRef.current = true;
    setError("");
    setUsernameOrEmail(account.username);
    setPassword(account.password);
    setActiveDemoRole(account.id);
    setLoading(true);

    try {
      await authenticate(account.username, account.password);
    } catch (err) {
      // Auto-provision the demo student account if not yet seeded in MongoDB
      if (account.id === "student" && err.response) {
        try {
          const regResponse = await authService.register({
            username: account.username,
            email: account.email,
            phone: "9876543210",
            yearOfStudy: 3,
            department: "Computer Science",
            password: account.password,
            role: "STUDENT",
          });
          if (regResponse && (regResponse.success || regResponse.data)) {
            completeAuthSession(regResponse, account.username);
            return;
          }
        } catch (regErr) {
          const regMsg =
            regErr.response?.data?.message ||
            "Demo student sign-in failed. Please verify your database connection.";
          setError(regMsg);
          return;
        }
      }
      if (!err.response || err.code === "ECONNABORTED") {
        authService.startBackendHealthMonitor();
      }
      const msg =
        err.response?.data?.message ||
        err.response?.data?.errors?.[0] ||
        (!err.response
          ? "Backend server is waking up. Please try again in a few seconds."
          : `Demo ${account.label} account not found. Please verify seeded users in MongoDB.`);
      setError(msg);
    } finally {
      submittingRef.current = false;
      setLoading(false);
      setActiveDemoRole(null);
    }
  };

  return (
    <div className="min-h-screen flex bg-[#f0f4f8] font-['Inter',system-ui,sans-serif] antialiased">
      {/* Left branding panel */}
      <div className="hidden lg:flex flex-col w-1/2 bg-[#0c2340] relative overflow-hidden">
        <div className="absolute inset-0" style={{ backgroundImage: "radial-gradient(circle at 20% 80%, rgba(59,130,246,0.25) 0%, transparent 50%), radial-gradient(circle at 80% 20%, rgba(99,102,241,0.2) 0%, transparent 50%)" }} />
        <div className="absolute inset-0 opacity-5" style={{ backgroundImage: "radial-gradient(circle, white 1px, transparent 1px)", backgroundSize: "28px 28px" }} />
        <div className="relative z-10 flex flex-col h-full p-12 justify-between">
          <div className="flex items-center gap-3">
            <div className="w-12 h-12 rounded-xl bg-blue-500 flex items-center justify-center">
              <Shield size={22} className="text-white" />
            </div>
            <div>
              <div className="text-white font-extrabold text-xl">Smart Hostel</div>
              <div className="text-blue-300 text-sm">Safety & Resource Platform</div>
            </div>
          </div>
          <div>
            <h2 className="text-4xl font-extrabold text-white leading-tight mb-5 tracking-tight">
              Safety. Attendance.<br />Resource Intelligence.
            </h2>
            <p className="text-blue-200 text-base leading-relaxed max-w-sm font-medium">
              An AI-assisted hostel platform with anomaly detection for student absences, visitor risk scoring, mess analytics, and resource monitoring.
            </p>
            <div className="mt-10 space-y-3">
              {[
                { icon: Activity, label: "Safety Anomaly Detection", sub: "Absence & visitor risk alerts" },
                { icon: Utensils, label: "Mess Analytics", sub: "Wastage tracking & ratings" },
                { icon: Droplets, label: "Resource Monitoring", sub: "Water, electricity & waste" },
                { icon: UserCheck, label: "Visitor Verification", sub: "ID checks & risk profiling" },
              ].map(({ icon: Icon, label, sub }) => (
                <div key={label} className="flex items-center gap-3 bg-white/10 backdrop-blur rounded-xl px-5 py-3">
                  <Icon size={17} className="text-blue-200 shrink-0" />
                  <div>
                    <div className="text-white text-sm font-semibold">{label}</div>
                    <div className="text-blue-300 text-xs">{sub}</div>
                  </div>
                </div>
              ))}
            </div>
          </div>
          <div className="text-blue-400 text-sm">© 2026 Smart Hostel Safety & Resource Platform</div>
        </div>
      </div>

      {/* Right login panel */}
      <div className="flex-1 flex items-center justify-center p-8">
        <div className="w-full max-w-sm">
          <div className="lg:hidden flex items-center gap-3 mb-10 justify-center">
            <div className="w-12 h-12 rounded-xl bg-blue-600 flex items-center justify-center">
              <Shield size={22} className="text-white" />
            </div>
            <div>
              <div className="font-bold text-gray-900 text-lg">Smart Hostel</div>
              <div className="text-gray-400 text-sm">Safety & Resource Platform</div>
            </div>
          </div>

          <div className="bg-white rounded-3xl shadow-xl border border-blue-100 p-10">
            <div className="mb-6">
              <h1 className="text-3xl font-extrabold text-gray-900 tracking-tight">Sign In</h1>
              <p className="text-gray-500 text-sm mt-2 font-medium">Enter your registered username or email</p>
            </div>

            <form onSubmit={handleSubmit} className="space-y-4">
              <div>
                <label className="text-sm font-bold text-gray-700 block mb-2">Username or Email</label>
                <div className="relative">
                  <Mail size={17} className="absolute left-4 top-1/2 -translate-y-1/2 text-gray-400" />
                  <input
                    type="text"
                    value={usernameOrEmail}
                    onChange={(e) => {
                      setUsernameOrEmail(e.target.value);
                      setError("");
                    }}
                    placeholder="Enter username or email"
                    className="w-full pl-12 pr-4 py-3.5 rounded-xl border border-gray-200 bg-[#f4f8fc] text-base focus:outline-none focus:ring-2 focus:ring-blue-500 transition-all"
                    autoComplete="username"
                  />
                </div>
              </div>

              <div>
                <div className="flex items-center justify-between mb-2">
                  <label className="text-sm font-bold text-gray-700">Password</label>
                  <button
                    type="button"
                    onClick={() => setIsForgotModalOpen(true)}
                    className="text-xs font-semibold text-blue-600 hover:text-blue-800 transition-all"
                  >
                    Forgot Password?
                  </button>
                </div>
                <div className="relative">
                  <Lock size={17} className="absolute left-4 top-1/2 -translate-y-1/2 text-gray-400" />
                  <input
                    type="password"
                    value={password}
                    onChange={(e) => {
                      setPassword(e.target.value);
                      setError("");
                    }}
                    placeholder="Enter password"
                    className="w-full pl-12 pr-4 py-3.5 rounded-xl border border-gray-200 bg-[#f4f8fc] text-base focus:outline-none focus:ring-2 focus:ring-blue-500 transition-all"
                    autoComplete="current-password"
                  />
                </div>
              </div>

              {serverWaking && !error && (
                <div className="flex items-center gap-2 p-2.5 bg-blue-50 rounded-xl border border-blue-100 text-xs text-blue-700 font-medium">
                  <span className="w-3.5 h-3.5 border-2 border-blue-300 border-t-blue-600 rounded-full animate-spin shrink-0" />
                  <span>Waking up backend server, this may take a few seconds...</span>
                </div>
              )}

              {error && (
                <div className="flex items-center gap-2 p-3 bg-red-50 rounded-xl border border-red-100 text-sm text-red-700 font-medium">
                  <AlertCircle size={16} className="shrink-0" />
                  <span>{error}</span>
                </div>
              )}

              <button
                type="submit"
                disabled={loading}
                className="w-full py-3.5 rounded-xl bg-blue-600 hover:bg-blue-700 disabled:opacity-60 text-white font-bold text-base transition-all shadow-md shadow-blue-200 flex items-center justify-center gap-2"
              >
                {loading ? (
                  <>
                    <span className="w-5 h-5 border-2 border-white/40 border-t-white rounded-full animate-spin" />
                    Signing in...
                  </>
                ) : (
                  "Sign In"
                )}
              </button>
            </form>

            {/* Compact interactive demo icons for all three roles */}
            <div className="mt-5 pt-4 border-t border-gray-100">
              <div className="flex items-center justify-between gap-3">
                <span className="text-[11px] font-bold uppercase tracking-wider text-gray-400">
                  Demo Access
                </span>
                <div className="flex items-center gap-2.5">
                  {DEMO_ACCOUNTS.map((account) => {
                    const Icon = account.icon;
                    const isSpinning = loading && activeDemoRole === account.id;
                    return (
                      <button
                        key={account.id}
                        type="button"
                        disabled={loading}
                        onClick={() => handleDemoLogin(account)}
                        title={`Demo sign in as ${account.label} (${account.username})`}
                        aria-label={`Demo sign in as ${account.label}`}
                        className="group flex flex-col items-center gap-1 focus:outline-none disabled:opacity-60 disabled:pointer-events-none"
                      >
                        <span
                          className={`w-9 h-9 rounded-xl border flex items-center justify-center transition-all duration-200 group-hover:-translate-y-0.5 group-hover:shadow-sm group-active:scale-90 group-focus-visible:ring-2 ${account.colorClass} ${isSpinning ? account.ringClass : ""}`}
                        >
                          {isSpinning ? (
                            <span className="w-4 h-4 border-2 border-current/30 border-t-current rounded-full animate-spin" />
                          ) : (
                            <Icon
                              size={16}
                              className="transition-transform duration-200 group-hover:scale-110"
                            />
                          )}
                        </span>
                        <span className="text-[10px] font-semibold text-gray-500 group-hover:text-gray-800 transition-colors">
                          {account.label}
                        </span>
                      </button>
                    );
                  })}
                </div>
              </div>
            </div>

            <div className="mt-5 text-center text-xs text-gray-500">
              Don't have an account?{" "}
              <button
                type="button"
                onClick={onRegister}
                className="font-bold text-blue-600 hover:text-blue-800 transition-colors"
              >
                Register
              </button>
            </div>
          </div>
        </div>
      </div>

      {/* Forgot Password Modal */}
      <ForgotPasswordModal
        isOpen={isForgotModalOpen}
        onClose={() => setIsForgotModalOpen(false)}
        onSuccess={() => setIsForgotModalOpen(false)}
      />
    </div>
  );
}
