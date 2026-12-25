package com.sharecamera.auth;

/**
 * Server-to-server calls to the login providers that are about the account itself, not about
 * verifying a login: obtaining Apple's refresh token and disconnecting the app from the
 * user's provider account on withdrawal. An interface so tests can stub the network calls.
 * Implementations never log tokens, codes or provider user ids.
 */
public interface ProviderAccountClient {

    /**
     * @param subject the "sub" of the identity token Apple returned with the refresh token
     */
    record AppleTokens(String refreshToken, String subject) {}

    /** False when the Kakao admin key is not configured. */
    boolean kakaoEnabled();

    /** False when Apple's team id, key id or private key is not configured. */
    boolean appleEnabled();

    /** Exchanges the authorization code of a Sign in with Apple login for a refresh token. */
    AppleTokens exchangeAppleCode(String authorizationCode);

    /** Unlinks the Kakao user from the app. Succeeds when the user is already unlinked. */
    void unlinkKakao(String kakaoUserId);

    /** Revokes the refresh token at Apple. Succeeds when it was revoked before. */
    void revokeApple(String refreshToken);
}
