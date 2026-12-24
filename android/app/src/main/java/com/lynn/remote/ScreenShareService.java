package com.lynn.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

public class ScreenShareService extends Service {
    public static final String ACTION_STATUS = "com.lynn.remote.STATUS";
    public static final String EXTRA_MSG = "msg";
    public static final String EXTRA_HOST = "host";
    public static final String EXTRA_PORT = "port";
    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";

    private static final String CHANNEL_ID = "lynn_remote";
    private static final int NOTIF_ID = 7;

    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build();
    private WebSocket socket;
    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private volatile boolean running;
    private volatile boolean paired;
    private long lastFrameAt;
    private int width;
    private int height;
    private int density;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        DisplayMetrics dm = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        wm.getDefaultDisplay().getRealMetrics(dm);
        width = Math.max(360, dm.widthPixels / 2);
        height = Math.max(640, dm.heightPixels / 2);
        density = dm.densityDpi;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            if (intent != null && intent.hasExtra(EXTRA_RESULT_CODE) && projection == null && paired) {
                startInForeground(true);
                int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
                Intent data;
                if (Build.VERSION.SDK_INT >= 33) {
                    data = intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent.class);
                } else {
                    data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
                }
                if (data != null) startCapture(resultCode, data);
                return START_STICKY;
            }

            startInForeground(false);
            if (intent == null) return START_NOT_STICKY;

            String host = intent.getStringExtra(EXTRA_HOST);
            int port = intent.getIntExtra(EXTRA_PORT, 17890);
            String token = intent.getStringExtra(EXTRA_TOKEN);
            if (host != null && token != null) connect(host, port, token);
            return START_STICKY;
        } catch (Exception e) {
            sendStatus("Sesi gagal dimulai");
            stopSelf();
            return START_NOT_STICKY;
        }
    }

    private void connect(String host, int port, String token) {
        stopSocket();
        sendStatus("Menghubungkan ke " + host + ":" + port);
        Request req = new Request.Builder().url("ws://" + host + ":" + port).build();
        socket = http.newWebSocket(req, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                try {
                    JSONObject hello = new JSONObject();
                    hello.put("type", "hello");
                    hello.put("token", token);
                    webSocket.send(hello.toString());
                } catch (Exception e) {
                    sendStatus("Gagal kirim pairing");
                }
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                handleText(text);
            }

            @Override
            public void onClosing(WebSocket webSocket, int code, String reason) {
                webSocket.close(1000, null);
            }

            @Override
            public void onClosed(WebSocket webSocket, int code, String reason) {
                paired = false;
                sendStatus("Koneksi PC terputus");
                stopCapture();
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable t, @Nullable Response response) {
                paired = false;
                sendStatus(describeConnectFailure(t));
                stopCapture();
            }
        });
    }

    private void handleText(String text) {
        try {
            JSONObject msg = new JSONObject(text);
            String type = msg.optString("type");
            if ("hello_ok".equals(type)) {
                paired = true;
                sendStatus("Pairing berhasil");
            } else if ("error".equals(type)) {
                sendStatus("Token ditolak");
            } else if ("stop".equals(type)) {
                sendStatus("PC menghentikan sesi");
                stopSelf();
            } else if ("pointer".equals(type) && running) {
                if (!RemoteControlService.isEnabled()) {
                    sendStatus("Kontrol ditolak: nyalakan izin Accessibility dulu");
                    return;
                }
                String action = msg.optString("action");
                if ("tap".equals(action)) {
                    RemoteControlService.tap((float) msg.optDouble("x"), (float) msg.optDouble("y"));
                } else if ("swipe".equals(action)) {
                    RemoteControlService.swipe(
                            (float) msg.optDouble("x1"),
                            (float) msg.optDouble("y1"),
                            (float) msg.optDouble("x2"),
                            (float) msg.optDouble("y2"));
                }
            }
        } catch (Exception ignored) {}
    }

    private void startCapture(int resultCode, Intent data) {
        try {
            startCaptureInternal(resultCode, data);
        } catch (Exception e) {
            stopCapture();
            sendStatus("Share layar gagal dimulai");
        }
    }

    private void startCaptureInternal(int resultCode, Intent data) {
        MediaProjectionManager mgr = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startInForeground(true);
        projection = mgr.getMediaProjection(resultCode, data);
        if (projection == null) {
            sendStatus("Izin share layar gagal");
            return;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                stopCapture();
                sendStatus("Share layar dihentikan");
            }
        }, new Handler(Looper.getMainLooper()));

        captureThread = new HandlerThread("lynn-capture");
        captureThread.start();
        captureHandler = new Handler(captureThread.getLooper());

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        imageReader.setOnImageAvailableListener(this::onImage, captureHandler);
        virtualDisplay = projection.createVirtualDisplay(
                "lynn-remote",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(),
                null,
                captureHandler);
        running = true;
        try {
            JSONObject ready = new JSONObject();
            ready.put("type", "ready");
            ready.put("w", width);
            ready.put("h", height);
            if (socket != null) socket.send(ready.toString());
        } catch (Exception ignored) {}
        sendStatus("SEDANG BERBAGI LAYAR — notifikasi tetap tampil sampai STOP");
    }

    private void onImage(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null || socket == null || !running) return;
            long now = System.currentTimeMillis();
            if (now - lastFrameAt < 120) return;
            lastFrameAt = now;

            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int rowPadding = rowStride - pixelStride * width;
            Bitmap bitmap = Bitmap.createBitmap(
                    width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888);
            bitmap.copyPixelsFromBuffer(buffer);
            Bitmap cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            cropped.compress(Bitmap.CompressFormat.JPEG, 50, out);
            byte[] jpeg = out.toByteArray();
            byte[] packet = new byte[jpeg.length + 1];
            packet[0] = 1;
            System.arraycopy(jpeg, 0, packet, 1, jpeg.length);
            socket.send(ByteString.of(packet));
            bitmap.recycle();
            cropped.recycle();
        } catch (Exception ignored) {
        } finally {
            if (image != null) image.close();
        }
    }

    private void startInForeground(boolean capturing) {
        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            int type = capturing
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    : ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
            startForeground(NOTIF_ID, notification, type);
        } else if (Build.VERSION.SDK_INT >= 29 && capturing) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, notification);
        }
    }

    private Notification buildNotification() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle("Lynn Remote aktif")
                .setContentText("Sesi pairing/share layar sedang berjalan")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Lynn Remote", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private String describeConnectFailure(Throwable t) {
        String message = t == null || t.getMessage() == null ? "" : t.getMessage();
        String lower = message.toLowerCase();
        Throwable cause = t;
        while (cause != null) {
            if (cause instanceof SocketTimeoutException) {
                return "Timeout: PC tidak merespons";
            }
            if (cause instanceof ConnectException && cause.getMessage() != null
                    && cause.getMessage().toLowerCase().contains("refused")) {
                return "Connection refused: PC menolak koneksi";
            }
            cause = cause.getCause();
        }
        if (lower.contains("refused") || lower.contains("econnrefused")) {
            return "Connection refused: PC menolak koneksi";
        }
        if (lower.contains("timeout") || lower.contains("timed out") || lower.contains("after 10000ms")
                || lower.contains("failed to connect")) {
            return "Timeout: PC tidak merespons";
        }
        return "Gagal konek ke PC";
    }

    private void sendStatus(String msg) {
        try {
            Intent i = new Intent(ACTION_STATUS);
            i.putExtra(EXTRA_MSG, msg);
            i.setPackage(getPackageName());
            sendBroadcast(i);
        } catch (Exception ignored) {}
    }

    private void stopCapture() {
        running = false;
        try {
            if (virtualDisplay != null) virtualDisplay.release();
        } catch (Exception ignored) {}
        virtualDisplay = null;
        try {
            if (imageReader != null) imageReader.close();
        } catch (Exception ignored) {}
        imageReader = null;
        try {
            if (projection != null) projection.stop();
        } catch (Exception ignored) {}
        projection = null;
        if (captureThread != null) {
            captureThread.quitSafely();
            captureThread = null;
        }
        captureHandler = null;
    }

    private void stopSocket() {
        try {
            if (socket != null) {
                socket.send("{\"type\":\"stopped\"}");
                socket.close(1000, "stop");
            }
        } catch (Exception ignored) {}
        socket = null;
        paired = false;
    }

    @Override
    public void onDestroy() {
        stopCapture();
        stopSocket();
        sendStatus("Sesi dihentikan");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
