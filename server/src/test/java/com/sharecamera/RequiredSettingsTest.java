package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sharecamera.config.RequiredSettings;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class RequiredSettingsTest {

    private static final Map<String, String> ALL = Map.of(
            "app.auth.jwt-secret", "dummy-secret",
            "app.auth.kakao.client-id", "dummy-client",
            "app.invite.base-url", "https://invite.test",
            "app.storage.endpoint", "https://storage.test",
            "app.storage.bucket", "dummy-bucket",
            "app.storage.access-key-id", "dummy-id",
            "app.storage.secret-access-key", "dummy-key");

    @Test
    void nothingIsMissingWhenAllAreThere() {
        assertThat(RequiredSettings.missing(ALL::get)).isEmpty();
    }

    @Test
    void absentBlankAndUnresolvedValuesAreNamedByTheirVariable() {
        Map<String, String> values = new HashMap<>(ALL);
        values.remove("app.auth.jwt-secret");
        values.put("app.storage.bucket", "  ");
        values.put("app.storage.endpoint", "${STORAGE_ENDPOINT}");

        assertThat(RequiredSettings.missing(values::get))
                .containsExactly("JWT_SECRET", "STORAGE_ENDPOINT", "STORAGE_BUCKET");
    }

    @Test
    void theStartFailsWithoutPrintingAValue() {
        MockEnvironment environment = new MockEnvironment();
        ALL.forEach(environment::setProperty);
        environment.setProperty("app.storage.secret-access-key", "${STORAGE_SECRET_ACCESS_KEY}");
        RequiredSettings settings = new RequiredSettings();
        settings.setEnvironment(environment);

        assertThatThrownBy(() -> settings.postProcessBeanFactory(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Missing environment variables: STORAGE_SECRET_ACCESS_KEY");
    }

    @Test
    void theLocalAndTestProfilesAreNotChecked() {
        for (String profile : new String[] {"local", "test"}) {
            MockEnvironment environment = new MockEnvironment();
            environment.setActiveProfiles(profile);
            RequiredSettings settings = new RequiredSettings();
            settings.setEnvironment(environment);
            settings.postProcessBeanFactory(null);
        }
    }
}
