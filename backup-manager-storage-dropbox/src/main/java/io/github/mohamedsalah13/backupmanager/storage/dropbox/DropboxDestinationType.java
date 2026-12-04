package io.github.mohamedsalah13.backupmanager.storage.dropbox;

import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationType;

import java.util.List;
import java.util.Map;

/**
 * A folder in a Dropbox app's space, for
 * {@link io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings}. Registered with
 * {@link java.util.ServiceLoader}, so settings offer it whenever this module is on the classpath.
 * The app secret and the tokens are kept in the settings' secret store.
 *
 * <p>A refresh token, with the app key and secret, is what a scheduled backup needs; an access
 * token expires after four hours and is only good for a trial.
 */
public final class DropboxDestinationType implements DestinationType {

    public static final String ID = "dropbox";

    static final String ROOT_PATH = "rootPath";
    static final String APP_KEY = "appKey";
    static final String APP_SECRET = "appSecret";
    static final String REFRESH_TOKEN = "refreshToken";
    static final String ACCESS_TOKEN = "accessToken";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Dropbox";
    }

    @Override
    public List<Field> fields() {
        return List.of(
                new Field(ROOT_PATH, Kind.TEXT, false, "Folder",
                        "Inside the app's Dropbox space; /backups when empty"),
                new Field(APP_KEY, Kind.TEXT, false, "App key", null),
                new Field(APP_SECRET, Kind.SECRET, false, "App secret", null),
                new Field(REFRESH_TOKEN, Kind.SECRET, false, "Refresh token",
                        "Lasts until it is revoked: what a scheduled backup needs"),
                new Field(ACCESS_TOKEN, Kind.SECRET, false, "Access token",
                        "Expires after four hours; only for a trial"));
    }

    @Override
    public StorageProvider create(String name, Map<String, String> values) {
        DropboxStorageProvider.Builder builder = DropboxStorageProvider.builder().name(name);
        String rootPath = value(values, ROOT_PATH);
        if (rootPath != null) {
            builder.rootPath(rootPath);
        }
        String refreshToken = value(values, REFRESH_TOKEN);
        String accessToken = value(values, ACCESS_TOKEN);
        if (refreshToken != null) {
            String appKey = value(values, APP_KEY);
            String appSecret = value(values, APP_SECRET);
            if (appKey == null || appSecret == null) {
                throw new BackupException.Configuration(
                        "Destination '" + name + "' has a refresh token, which needs the app key and secret too");
            }
            builder.refreshToken(refreshToken, appKey, appSecret);
            if (accessToken != null) {
                builder.accessToken(accessToken);
            }
        } else if (accessToken != null) {
            builder.accessToken(accessToken);
        } else {
            throw new BackupException.Configuration("Destination '" + name
                    + "' needs a refresh token with the app key and secret, or an access token");
        }
        return builder.build();
    }

    @Override
    public String summary(Map<String, String> values) {
        String rootPath = value(values, ROOT_PATH);
        return rootPath != null ? rootPath : "/backups";
    }

    private static String value(Map<String, String> values, String key) {
        String value = values.get(key);
        return value == null || value.isBlank() ? null : value.trim();
    }
}
