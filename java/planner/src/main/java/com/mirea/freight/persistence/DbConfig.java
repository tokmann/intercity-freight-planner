package com.mirea.freight.persistence;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

public final class DbConfig {
    private final String url;
    private final String user;
    private final String password;

    public DbConfig(String url, String user, String password) {
        if (url == null || !url.startsWith("jdbc:postgresql:") || user == null || user.isBlank()) {
            throw new IllegalArgumentException("Укажите DB_URL и DB_USER; пароль задается в DB_PASSWORD");
        }
        this.url = url;
        this.user = user;
        this.password = password;
    }

    public static DbConfig fromEnvironment() {
        return new DbConfig(System.getenv("DB_URL"), System.getenv("DB_USER"), System.getenv("DB_PASSWORD"));
    }

    public Connection open() throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", user);
        if (password != null) properties.setProperty("password", password);
        properties.setProperty("connectTimeout", "5");
        properties.setProperty("socketTimeout", "30");
        properties.setProperty("ApplicationName", "freight-planner");
        return DriverManager.getConnection(url, properties);
    }
}
