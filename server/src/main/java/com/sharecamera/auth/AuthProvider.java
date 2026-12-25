package com.sharecamera.auth;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;

public enum AuthProvider {
    KAKAO("kakao"),
    APPLE("apple");

    private final String wire;

    AuthProvider(String wire) {
        this.wire = wire;
    }

    /** Value used in the API and in auth_identities.provider. */
    public String wire() {
        return wire;
    }

    public static AuthProvider fromWire(String value) {
        for (AuthProvider provider : values()) {
            if (provider.wire.equals(value)) {
                return provider;
            }
        }
        throw new ApiException(ErrorCode.VALIDATION, "지원하지 않는 로그인 방식이에요.");
    }
}
