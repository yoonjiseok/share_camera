package com.sharecamera.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Stops the start, before any bean is made, when a setting the server cannot work without is
 * missing. Not checked with the "local" and "test" profiles. The message names environment
 * variables and never holds a value.
 */
@Component
public class RequiredSettings implements BeanFactoryPostProcessor, EnvironmentAware {

    private static final Map<String, String> REQUIRED = new LinkedHashMap<>();

    static {
        REQUIRED.put("app.auth.jwt-secret", "JWT_SECRET");
        REQUIRED.put("app.auth.kakao.client-id", "KAKAO_CLIENT_ID");
        REQUIRED.put("app.invite.base-url", "INVITE_BASE_URL");
        REQUIRED.put("app.storage.endpoint", "STORAGE_ENDPOINT");
        REQUIRED.put("app.storage.bucket", "STORAGE_BUCKET");
        REQUIRED.put("app.storage.access-key-id", "STORAGE_ACCESS_KEY_ID");
        REQUIRED.put("app.storage.secret-access-key", "STORAGE_SECRET_ACCESS_KEY");
    }

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        if (environment.acceptsProfiles(Profiles.of("local", "test"))) {
            return;
        }
        // The binder leaves a "${NAME}" whose variable is not set as it is written.
        Binder binder = Binder.get(environment);
        List<String> missing =
                missing(property -> binder.bind(property, String.class).orElse(null));
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Missing environment variables: " + String.join(", ", missing));
        }
    }

    /** @return the variables whose property is absent, blank or an unresolved placeholder */
    public static List<String> missing(Function<String, String> property) {
        List<String> missing = new ArrayList<>();
        REQUIRED.forEach((name, variable) -> {
            String value = property.apply(name);
            if (value == null || value.isBlank() || value.contains("${")) {
                missing.add(variable);
            }
        });
        return missing;
    }
}
