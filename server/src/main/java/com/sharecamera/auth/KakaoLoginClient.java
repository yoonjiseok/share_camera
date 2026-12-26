package com.sharecamera.auth;

/** Kakao's web authorization-code login. An interface so tests can stub the network calls. */
public interface KakaoLoginClient {

    /**
     * Exchanges the authorization code the browser received and reads who it belongs to.
     *
     * @return Kakao's stable user id
     * @throws com.sharecamera.common.ApiException UNAUTHORIZED when Kakao does not accept the code
     */
    String kakaoUserId(String code, String redirectUri);
}
