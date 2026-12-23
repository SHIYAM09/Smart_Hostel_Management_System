package com.hostel.authz.security;

/**
 * SecurityContext Authentication details carrying the verified Oracle user ID and email from JWT claims.
 */
public record AuthenticatedUserDetails(
        Long oracleUserId,
        String username,
        String email,
        Object webDetails
) {}
