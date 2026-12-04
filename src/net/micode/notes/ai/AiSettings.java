package net.micode.notes.ai;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.InputType;
import android.util.Base64;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import net.micode.notes.R;
import java.net.URI;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** User-provisioned gateway credential, encrypted with the Android Keystore. */
public final class AiSettings {
    private static final String PREFS = "notes_ai", KEY = "notes_ai_access_v1";
    private AiSettings() { }
    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    public static boolean enabled(Context context) { return prefs(context).getBoolean("enabled", false); }
    public static String url(Context context) { return prefs(context).getString("url", ""); }
    public static String model(Context context) { return prefs(context).getString("model", ""); }
    public static void selectModel(Context context, String model) {
        if (enabled(context) && model != null && model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}")) {
            prefs(context).edit().putString("model", model).apply();
        }
    }
    public static String token(Context context) throws Exception {
        SharedPreferences prefs = prefs(context);
        if (!enabled(context)) { throw new IllegalStateException("AI disabled"); }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(prefs.getString("token", ""), Base64.NO_WRAP)), "UTF-8");
    }
    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (!store.containsAlias(KEY)) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            generator.generateKey();
        }
        return (SecretKey) store.getKey(KEY, null);
    }
    public static void save(Context context, String endpoint, String credential, boolean enabled) throws Exception {
        if (!enabled) { prefs(context).edit().clear().apply(); return; }
        endpoint = endpoint.trim().replaceAll("/+$", "");
        URI uri = new URI(endpoint);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null || credential.length() < 16
                || credential.length() > 512 || !credential.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid gateway configuration");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key());
        String encrypted = Base64.encodeToString(cipher.doFinal(credential.getBytes("UTF-8")), Base64.NO_WRAP);
        if (!prefs(context).edit().putString("url", endpoint).putString("token", encrypted).remove("model")
                .putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)).putBoolean("enabled", true).commit()) {
            throw new IllegalStateException("Could not save AI settings");
        }
    }
    public static void show(Activity activity) {
        show(activity, () -> { });
    }
    public static void show(Activity activity, Runnable onSaved) {
        LinearLayout form = new LinearLayout(activity); form.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * activity.getResources().getDisplayMetrics().density); form.setPadding(pad, pad, pad, pad);
        CheckBox enable = new CheckBox(activity); enable.setText(R.string.ai_enable); enable.setChecked(enabled(activity)); form.addView(enable);
        EditText endpoint = new EditText(activity); endpoint.setHint(R.string.ai_endpoint); endpoint.setText(url(activity));
        endpoint.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI); endpoint.setSingleLine(true); form.addView(endpoint);
        EditText credential = new EditText(activity); credential.setHint(R.string.ai_credential);
        credential.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        credential.setSaveEnabled(false); credential.setSingleLine(true); form.addView(credential);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(R.string.ai_settings).setView(form)
                .setMessage(R.string.ai_settings_help).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                String token = credential.getText().toString();
                if (enable.isChecked() && token.isEmpty() && enabled(activity)) { token = token(activity); }
                save(activity, endpoint.getText().toString(), token, enable.isChecked()); dialog.dismiss(); onSaved.run();
            } catch (Exception error) { Toast.makeText(activity, R.string.ai_settings_invalid, Toast.LENGTH_LONG).show(); }
        }));
        dialog.show();
    }
}
