package com.sharecamera.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sharecamera.config.AppProperties;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/** The Apple private key as it arrives through an environment variable, and the token encryption. */
class ProviderKeysTest {

    @Test
    void thePrivateKeyIsReadFromPemTextWithRealOrEscapedLineBreaksOrNone() throws Exception {
        // A throwaway key generated for this test run.
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair pair = generator.generateKeyPair();
        String base64 = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded());
        String pem = "-----BEGIN PRIVATE KEY-----\n" + base64 + "\n-----END PRIVATE KEY-----\n";

        for (String form : new String[] {pem, pem.replace("\n", "\\n"), pem.replace("\n", "")}) {
            ECPrivateKey parsed = RemoteProviderAccountClient.parsePrivateKey(form);
            // A JWT signed with the parsed key verifies with the generated public key (ES256, as Apple expects).
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.ES256).keyID("DUMMYKEYID").build(),
                    new JWTClaimsSet.Builder().issuer("DUMMYTEAM").build());
            jwt.sign(new ECDSASigner(parsed));
            assertThat(jwt.verify(new ECDSAVerifier((ECPublicKey) pair.getPublic()))).isTrue();
        }

        assertThatThrownBy(() -> RemoteProviderAccountClient.parsePrivateKey("not a key"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("not a key");
    }

    @Test
    void tokensAreEncryptedWithAFreshNonceAndOnlyDecryptWithTheSameKey() {
        TokenCipher cipher = cipher("YWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWE=");
        TokenCipher otherKey = cipher("YmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmI=");

        String first = cipher.encrypt("dummy-refresh-token");
        String second = cipher.encrypt("dummy-refresh-token");

        assertThat(cipher.enabled()).isTrue();
        assertThat(first).isNotEqualTo(second).doesNotContain("dummy-refresh-token");
        assertThat(cipher.decrypt(first)).isEqualTo("dummy-refresh-token");
        assertThat(cipher.decrypt(second)).isEqualTo("dummy-refresh-token");
        assertThatThrownBy(() -> otherKey.decrypt(first)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("tampered" + first)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void withoutAKeyTheCipherIsOffAndAWrongKeyIsRejectedAtStartup() {
        assertThat(cipher("").enabled()).isFalse();
        assertThat(cipher(null).enabled()).isFalse();
        assertThatThrownBy(() -> cipher("c2hvcnQ=")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher("not base64 !!")).isInstanceOf(IllegalStateException.class);
    }

    private static TokenCipher cipher(String key) {
        AppProperties.Apple apple = new AppProperties.Apple(null, null, null, null, null, null, key, null, null);
        AppProperties.Auth auth = new AppProperties.Auth(null, null, null, null, apple, null);
        return new TokenCipher(new AppProperties(auth, null, null, null, null, null, null, null, null, null, null, null));
    }
}
