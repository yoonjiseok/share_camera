package com.sharecamera.auth;

/**
 * Server-to-server calls to Kakao that are about the account itself, not about a login:
 * disconnecting the site from the user's Kakao account on withdrawal. An interface so tests
 * can stub the network call. Implementations never log Kakao user ids.
 */
public interface ProviderAccountClient {

    /** False when the Kakao admin key is not configured. */
    boolean kakaoEnabled();

    /** Unlinks the Kakao user from the app. Succeeds when the user is already unlinked. */
    void unlinkKakao(String kakaoUserId);
}
