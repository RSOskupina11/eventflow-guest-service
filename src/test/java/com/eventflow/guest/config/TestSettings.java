package com.eventflow.guest.config;

import com.eventflow.etcd.config.ConfigurationProvider;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

public final class TestSettings {
    private TestSettings() {}

    public static MockEnvironment environment() {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yaml"));
        var environment = new MockEnvironment();
        environment.getPropertySources().addLast(new PropertiesPropertySource("defaults", yaml.getObject()));
        return environment;
    }

    public static ConfigurationProvider provider() {
        return new ConfigurationProvider(environment(), GuestSettings.dynamicSchema());
    }

    public static GuestSettings guest(ConfigurationProvider provider) {
        return new GuestSettings(provider);
    }
}
