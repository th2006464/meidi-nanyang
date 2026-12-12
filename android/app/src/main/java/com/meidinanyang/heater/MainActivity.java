package com.meidinanyang.heater;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int IMPORT_PROFILE = 101;
    private static final int EXPORT_PROFILE = 102;
    private static final int REFRESH_INTERVAL_MS = 20000;
    private static final int RETRY_INTERVAL_MS = 5000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable poll = () -> request(null, false);

    private DeviceStore store;
    private DeviceStore.Profile profile;
    private HeaterClient.Status lastStatus;
    private boolean active;
    private boolean busy;
    private boolean importing;
    private boolean stale;

    private TextView measured;
    private TextView setPoint;
    private TextView status;
    private Button refresh;
    private Button deviceButton;
    private final Button[] quick = new Button[2];
    private final Button[] presets = new Button[2];

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        store = new DeviceStore(this);
        try {
            profile = store.load();
        } catch (Exception ignored) {
            // A replaced or inaccessible Keystore entry requires one-time setup again.
        }
        buildPage();
        if (profile == null) {
            setStatus("连接设备后即可查看水温", false);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        active = true;
        if (!importing) {
            request(null, true);
        }
    }

    @Override protected void onStop() {
        active = false;
        handler.removeCallbacks(poll);
        super.onStop();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        super.onDestroy();
    }

    private void buildPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(color(R.color.page));
        scroll.setFillViewport(true);
        setContentView(scroll);

        LinearLayout outer = column();
        outer.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        outer.setPadding(dp(20), dp(12), dp(20), dp(24));
        scroll.addView(outer, new ScrollView.LayoutParams(-1, -2));

        LinearLayout content = column();
        int available = getResources().getDisplayMetrics().widthPixels - dp(40);
        outer.addView(content, new LinearLayout.LayoutParams(Math.min(available, dp(560)), -2));

        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(header, new LinearLayout.LayoutParams(-1, -2));
        TextView title = text("热水器", 31, R.color.text, true);
        title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        deviceButton = button(profile == null ? "连接设备" : "设备设置",
                R.color.action, R.color.surface, 16, 15);
        deviceButton.setOnClickListener(v -> showDeviceSettings(null));
        header.addView(deviceButton, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout card = column();
        card.setPadding(dp(20), dp(14), dp(20), dp(17));
        GradientDrawable cardFill = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {color(R.color.hero_top), color(R.color.hero_bottom)});
        cardFill.setCornerRadius(dp(25));
        cardFill.setStroke(dp(1), color(R.color.hero_edge));
        card.setBackground(cardFill);
        add(content, card, 14);

        LinearLayout cardHeader = row();
        cardHeader.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(cardHeader, new LinearLayout.LayoutParams(-1, -2));
        TextView currentLabel = text("当前水温", 16, R.color.subtext, true);
        cardHeader.addView(currentLabel, new LinearLayout.LayoutParams(0, -2, 1));
        refresh = button("刷新", R.color.action, R.color.surface, 18, 14);
        refresh.setOnClickListener(v -> request(null, true));
        cardHeader.addView(refresh, new LinearLayout.LayoutParams(-2, -2));

        measured = text("— °C", 63, R.color.text, true);
        measured.setLetterSpacing(-0.055f);
        measured.setFontFeatureSettings("tnum");
        add(card, measured, 0);
        setPoint = text("设定温度  —", 16, R.color.subtext, false);
        add(card, setPoint, 5);
        status = text("", 14, R.color.subtext, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(card, status, 9);

        section(content, "快捷调温", 24);
        LinearLayout actions = row();
        add(content, actions, 9);
        for (int i = 0; i < 2; i++) {
            final int index = i;
            quick[i] = button("", R.color.on_action, R.color.action, 21, 25);
            quick[i].setMinHeight(dp(72));
            quick[i].setOnClickListener(v -> request(store.temperature(index), true));
            LinearLayout.LayoutParams width = new LinearLayout.LayoutParams(0, -1, 1);
            if (i == 1) {
                width.setMarginStart(dp(12));
            }
            actions.addView(quick[i], width);
        }

        section(content, "预设温度", 24);
        LinearLayout group = column();
        group.setBackground(shape(R.color.surface, 20));
        add(content, group, 8);
        for (int i = 0; i < 2; i++) {
            if (i > 0) {
                View line = new View(this);
                line.setBackgroundColor(color(R.color.divider));
                LinearLayout.LayoutParams separator = new LinearLayout.LayoutParams(-1, dp(1));
                separator.setMargins(dp(16), 0, dp(16), 0);
                group.addView(line, separator);
            }
            final int index = i;
            presets[i] = button("", R.color.text, R.color.surface, 17, 16);
            presets[i].setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            presets[i].setOnClickListener(v -> editPreset(index));
            group.addView(presets[i], new LinearLayout.LayoutParams(-1, -2));
        }
        updateControls();
    }

    private void request(Integer target, boolean announce) {
        handler.removeCallbacks(poll);
        if (!active || busy) {
            return;
        }
        if (profile == null) {
            if (target != null) {
                showDeviceSettings(null);
            }
            return;
        }
        DeviceStore.Profile requestedProfile = profile;
        busy = true;
        if (target != null) {
            setStatus("正在设置 " + target + " °C…", false);
        } else if (announce || lastStatus == null) {
            setStatus("正在读取水温…", false);
        }
        updateControls();
        worker.execute(() -> {
            try {
                HeaterClient.Status read = HeaterClient.communicate(
                        requestedProfile.ip, requestedProfile.token, requestedProfile.key, target);
                handler.post(() -> finishRequest(requestedProfile, read, target, null));
            } catch (Exception error) {
                String reason = errorMessage(error);
                handler.post(() -> finishRequest(requestedProfile, null, target, reason));
            }
        });
    }

    private void finishRequest(DeviceStore.Profile requestedProfile, HeaterClient.Status read,
            Integer requested, String error) {
        if (isDestroyed()) {
            return;
        }
        busy = false;
        if (profile != requestedProfile) {
            updateControls();
            request(null, true);
            return;
        }
        stale = read == null;
        if (read != null) {
            lastStatus = read;
            setStatus(requested != null ? "设备已确认 " + read.target + " °C"
                    : (read.heating ? "正在加热" : "待机 · 设备传感器 " + read.current + " °C"), false);
        } else {
            setStatus(error + "。正在自动重连。", true);
        }
        showReading();
        updateControls();
        if (active) {
            handler.postDelayed(poll, stale ? RETRY_INTERVAL_MS : REFRESH_INTERVAL_MS);
        }
    }

    private void showReading() {
        measured.setText(lastStatus == null || stale || !lastStatus.heating
                ? "— °C" : lastStatus.current + " °C");
        setPoint.setText(lastStatus == null ? "设定温度  —" : "设定温度  "
                + lastStatus.target + " °C" + (stale ? "（上次读取）" : ""));
    }

    private void setStatus(String message, boolean error) {
        status.setTextColor(color(error ? R.color.error : R.color.subtext));
        status.setText(message);
    }

    private void updateControls() {
        deviceButton.setText(profile == null ? "连接设备" : "设备设置");
        deviceButton.setEnabled(!busy);
        refresh.setEnabled(!busy && profile != null);
        refresh.setAlpha(refresh.isEnabled() ? 1f : 0.55f);
        for (int i = 0; i < 2; i++) {
            int degrees = store.temperature(i);
            String name = i == 0 ? "预设一" : "预设二";
            quick[i].setText(degrees + " °C");
            quick[i].setContentDescription("快捷调温，" + name + "，设置为 " + degrees + " 摄氏度");
            quick[i].setEnabled(!busy && profile != null);
            quick[i].setAlpha(quick[i].isEnabled() ? 1f : 0.55f);
            presets[i].setText(name + "     " + degrees + " °C     ›");
            presets[i].setContentDescription("编辑" + name + "，当前 " + degrees + " 摄氏度");
        }
    }

    private void editPreset(int index) {
        NumberPicker picker = new NumberPicker(this);
        picker.setMinValue(HeaterClient.MIN);
        picker.setMaxValue(HeaterClient.MAX);
        picker.setValue(store.temperature(index));
        picker.setWrapSelectorWheel(false);
        picker.setFormatter(value -> value + " °C");
        LinearLayout panel = column();
        panel.setGravity(Gravity.CENTER);
        panel.addView(picker, new LinearLayout.LayoutParams(-2, -2));
        new AlertDialog.Builder(this).setTitle(index == 0 ? "编辑预设一" : "编辑预设二")
                .setView(panel).setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> {
                    picker.clearFocus();
                    store.temperature(index, picker.getValue());
                    updateControls();
                }).show();
    }

    private void showDeviceSettings(DeviceStore.Profile imported) {
        if (busy) {
            return;
        }
        DeviceStore.Profile suggested = imported != null ? imported : profile;
        LinearLayout fields = column();
        fields.setPadding(dp(21), dp(5), dp(21), dp(8));
        EditText ip = field(fields, "设备 IPv4", suggested == null ? "" : suggested.ip, false);
        EditText token = field(fields, "设备 Token", suggested == null ? "" : suggested.token, true);
        EditText key = field(fields, "设备 Key", suggested == null ? "" : suggested.key, true);
        Button find = button("自动查找热水器", R.color.action, R.color.surface, 16, 15);
        add(fields, find, 6);
        find.setOnClickListener(view -> {
            find.setEnabled(false);
            find.setText("正在查找…");
            worker.execute(() -> {
                String found = null;
                try {
                    found = HeaterClient.discover(java.net.InetAddress.getByName("255.255.255.255"))
                            .address.getHostAddress();
                } catch (Exception ignored) {
                    // Manual IPv4 input remains available on networks that filter broadcasts.
                }
                String result = found;
                handler.post(() -> {
                    find.setEnabled(true);
                    find.setText("自动查找热水器");
                    if (result == null) {
                        ip.setError("未找到设备，请检查 Wi-Fi 或手动输入 IP");
                    } else {
                        ip.setError(null);
                        ip.setText(result);
                    }
                });
            });
        });
        Button meiju = button("美居登录获取 Token", R.color.action, R.color.surface, 16, 15);
        add(fields, meiju, 4);
        meiju.setOnClickListener(view -> promptMeiju(ip, token, key, meiju));
        if (profile != null && lastStatus != null) {
            Button export = button("导出设备配置", R.color.action, R.color.surface, 16, 15);
            add(fields, export, 4);
            export.setOnClickListener(view -> new AlertDialog.Builder(this)
                    .setTitle("导出设备配置")
                    .setMessage("导出的文件包含设备 Token 和 Key。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("选择保存位置", (warning, which) -> openExport())
                    .show());
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("连接热水器")
                .setView(scroll).setNegativeButton("取消", null)
                .setNeutralButton("导入配置", (d, w) -> openImport())
                .setPositiveButton("保存并连接", null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(button -> saveProfile(dialog, ip, token, key)));
        dialog.show();
    }

    private void promptMeiju(EditText ip, EditText token, EditText key, Button meiju) {
        LinearLayout fields = column();
        fields.setPadding(dp(21), dp(5), dp(21), dp(8));
        EditText account = field(fields, "绑定设备的美居账号", "", false);
        EditText password = field(fields, "美居密码", "", true);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("获取局域网凭据")
                .setView(fields).setNegativeButton("取消", null)
                .setPositiveButton("登录并验证", null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(button -> {
                    String username = account.getText().toString().trim();
                    String secret = password.getText().toString();
                    if (username.isEmpty() || secret.isEmpty()) {
                        password.setError("请填写美居账号和密码");
                        return;
                    }
                    String address = ip.getText().toString().trim();
                    password.setText("");
                    dialog.dismiss();
                    meiju.setEnabled(false);
                    meiju.setText("正在获取并验证凭据…");
                    worker.execute(() -> provisionFromMeiju(address, username, secret, ip, token, key, meiju));
                }));
        dialog.show();
    }

    private void provisionFromMeiju(String address, String account, String password,
            EditText ip, EditText token, EditText key, Button meiju) {
        DeviceStore.Profile selected = null;
        String failure = "美居返回的凭据未通过本机验证";
        try {
            HeaterClient.Device device = HeaterClient.discover(address.isEmpty()
                    ? java.net.InetAddress.getByName("255.255.255.255")
                    : HeaterClient.localAddress(address));
            for (DeviceStore.Profile candidate : new MeijuClient(account).fetch(account, password, device)) {
                try {
                    HeaterClient.communicate(candidate.ip, candidate.token, candidate.key, null);
                    selected = candidate;
                    break;
                } catch (Exception ignored) {
                    // Midea can return credentials for both representations of the device ID.
                }
            }
        } catch (Exception error) {
            failure = error instanceof java.io.IOException ? errorMessage(error) : "无法解析美居应答";
        }
        DeviceStore.Profile result = selected;
        String message = failure;
        handler.post(() -> {
            meiju.setEnabled(true);
            meiju.setText("美居登录获取 Token");
            if (result == null) {
                meiju.setError(message);
                android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
            } else {
                meiju.setError(null);
                ip.setText(result.ip);
                token.setText(result.token);
                key.setText(result.key);
                android.widget.Toast.makeText(this, "凭据已验证，点击保存并连接", android.widget.Toast.LENGTH_LONG).show();
            }
        });
    }

    private void saveProfile(AlertDialog dialog, EditText ip, EditText token, EditText key) {
        try {
            DeviceStore.Profile replacement = new DeviceStore.Profile(
                    ip.getText().toString(), token.getText().toString(), key.getText().toString());
            store.save(replacement);
            profile = replacement;
            lastStatus = null;
            showReading();
            updateControls();
            dialog.dismiss();
            request(null, true);
        } catch (Exception error) {
            String reason = error instanceof IllegalArgumentException || error instanceof java.io.IOException
                    ? error.getMessage() : "无法保存设备配置，请重新输入";
            key.setError(reason);
        }
    }

    private EditText field(LinearLayout parent, String label, String value, boolean secret) {
        TextView caption = text(label, 14, R.color.subtext, true);
        add(parent, caption, 8);
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | (secret
                ? InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                : InputType.TYPE_TEXT_VARIATION_URI));
        field.setText(value);
        field.setId(View.generateViewId());
        caption.setLabelFor(field.getId());
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        add(parent, field, 0);
        return field;
    }

    private void openImport() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        importing = true;
        startActivityForResult(intent, IMPORT_PROFILE);
    }

    private void openExport() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, "heater.heater-profile.json");
        startActivityForResult(intent, EXPORT_PROFILE);
    }

    private void saveExport(Intent data) {
        if (data == null || data.getData() == null || profile == null) {
            return;
        }
        try (java.io.OutputStream stream = getContentResolver().openOutputStream(data.getData(), "wt")) {
            if (stream == null) {
                throw new java.io.IOException();
            }
            JSONObject json = new JSONObject();
            json.put("host", profile.ip);
            json.put("token", profile.token);
            json.put("key", profile.key);
            stream.write(json.toString().getBytes(StandardCharsets.UTF_8));
            android.widget.Toast.makeText(this, "配置已导出", android.widget.Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
            new AlertDialog.Builder(this).setTitle("无法保存配置")
                    .setPositiveButton("好", null).show();
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == EXPORT_PROFILE && result == RESULT_OK) {
            saveExport(data);
            return;
        }
        if (code != IMPORT_PROFILE) {
            return;
        }
        importing = false;
        if (result != RESULT_OK || data == null || data.getData() == null) {
            request(null, false);
            return;
        }
        try (InputStream stream = getContentResolver().openInputStream(data.getData())) {
            if (stream == null) {
                throw new IllegalArgumentException();
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[512];
            int count;
            while ((count = stream.read(chunk)) != -1) {
                if (buffer.size() + count > 4096) {
                    throw new IllegalArgumentException();
                }
                buffer.write(chunk, 0, count);
            }
            JSONObject json = new JSONObject(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
            showDeviceSettings(DeviceStore.Profile.fromJson(json));
        } catch (Exception ignored) {
            new AlertDialog.Builder(this).setTitle("无法导入配置")
                    .setMessage("请选择本工具生成的设备配置 JSON。")
                    .setPositiveButton("好", null).show();
        }
    }

    private String errorMessage(Exception error) {
        if (error instanceof SocketTimeoutException) {
            return "连接超时，请检查手机和热水器是否在同一 Wi-Fi";
        }
        if (error instanceof java.security.GeneralSecurityException) {
            return "设备应答无法验证，请检查设备凭据";
        }
        if (error instanceof java.net.SocketException) {
            return "局域网连接失败，请检查 Wi-Fi 后刷新";
        }
        return error.getMessage() == null ? "读取设备失败，请重试" : error.getMessage();
    }

    private void section(LinearLayout parent, String title, int margin) {
        TextView heading = text(title, 19, R.color.text, true);
        heading.setAccessibilityHeading(true);
        add(parent, heading, margin);
    }

    private void add(LinearLayout parent, View child, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        parent.addView(child, params);
    }

    private TextView text(String label, int size, int foreground, boolean strong) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color(foreground));
        view.setTypeface(Typeface.create(strong ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return view;
    }

    private Button button(String label, int foreground, int background, int radius, int size) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(size);
        button.setTextColor(color(foreground));
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(14), dp(8), dp(14), dp(8));
        button.setStateListAnimator(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(color(R.color.press)),
                shape(background, radius), null));
        return button;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color(color));
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private int color(int resource) {
        return getColor(resource);
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }
}
