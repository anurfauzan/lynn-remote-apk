package com.lynn.remote;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;

public class MainActivity extends AppCompatActivity {
    private static final int REQ_CAPTURE = 2001;
    private static final int REQ_NOTIF = 2002;
    private static final int REQ_CAMERA = 2003;

    private TextView statusText;
    private EditText hostInput, portInput, tokenInput;
    private String host;
    private int port = 17890;
    private String token;

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String msg = intent.getStringExtra(ScreenShareService.EXTRA_MSG);
            if (msg != null) {
                statusText.setText(msg);
                if (msg.startsWith("Pairing berhasil")) requestShare();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statusText = findViewById(R.id.statusText);
        hostInput = findViewById(R.id.hostInput);
        portInput = findViewById(R.id.portInput);
        tokenInput = findViewById(R.id.tokenInput);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }

        findViewById(R.id.scanBtn).setOnClickListener(v -> startScan());
        findViewById(R.id.manualBtn).setOnClickListener(v -> pairManual());
        findViewById(R.id.shareBtn).setOnClickListener(v -> requestShare());
        findViewById(R.id.accessBtn).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        findViewById(R.id.stopBtn).setOnClickListener(v -> {
            stopService(new Intent(this, ScreenShareService.class));
            statusText.setText("Sesi dihentikan");
        });
    }

    private void startScan() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQ_CAMERA);
            return;
        }
        new IntentIntegrator(this)
                .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                .setPrompt("Scan QR dari Lynn Remote di PC")
                .setBeepEnabled(false)
                .setOrientationLocked(true)
                .initiateScan();
    }

    private void pairManual() {
        host = hostInput.getText().toString().trim();
        token = tokenInput.getText().toString().trim();
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException e) {
            port = 17890;
        }
        if (host.isEmpty() || token.isEmpty()) {
            Toast.makeText(this, "IP dan token wajib diisi", Toast.LENGTH_SHORT).show();
            return;
        }
        startPairing();
    }

    private void applyUri(String raw) {
        try {
            Uri uri = Uri.parse(raw);
            if (!"lynnremote".equals(uri.getScheme())) {
                Toast.makeText(this, "QR bukan Lynn Remote", Toast.LENGTH_SHORT).show();
                return;
            }
            host = uri.getQueryParameter("host");
            token = uri.getQueryParameter("token");
            String p = uri.getQueryParameter("port");
            port = p == null ? 17890 : Integer.parseInt(p);
            hostInput.setText(host);
            portInput.setText(String.valueOf(port));
            tokenInput.setText(token);
            startPairing();
        } catch (Exception e) {
            Toast.makeText(this, "QR tidak valid", Toast.LENGTH_SHORT).show();
        }
    }

    private void startPairing() {
        Intent i = new Intent(this, ScreenShareService.class);
        i.putExtra(ScreenShareService.EXTRA_HOST, host);
        i.putExtra(ScreenShareService.EXTRA_PORT, port);
        i.putExtra(ScreenShareService.EXTRA_TOKEN, token);
        startForegroundService(i);
        statusText.setText("Pairing dimulai...");
    }

    private void requestShare() {
        if (host == null || token == null) {
            Toast.makeText(this, "Pairing dulu lewat QR", Toast.LENGTH_SHORT).show();
            return;
        }
        MediaProjectionManager mgr = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        IntentResult scan = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (scan != null) {
            if (scan.getContents() != null) applyUri(scan.getContents());
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CAPTURE && resultCode == RESULT_OK && data != null) {
            Intent i = new Intent(this, ScreenShareService.class);
            i.putExtra(ScreenShareService.EXTRA_RESULT_CODE, resultCode);
            i.putExtra(ScreenShareService.EXTRA_RESULT_DATA, data);
            startForegroundService(i);
        } else if (requestCode == REQ_CAPTURE) {
            statusText.setText("Share layar dibatalkan");
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA
                && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startScan();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(ScreenShareService.ACTION_STATUS);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(statusReceiver, filter);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(statusReceiver);
        } catch (Exception ignored) {}
    }
}
