package com.sharecamera.auth;

/** Verifies a login token with the provider. Exists as an interface so tests can stub the network call. */
public interface SocialTokenVerifier {

    /**
     * @return the provider's stable user id for the token owner
     * @throws com.sharecamera.common.ApiException UNAUTHORIZED when the token is not valid for this app
     */
    String verify(AuthProvider provider, String token);
}
