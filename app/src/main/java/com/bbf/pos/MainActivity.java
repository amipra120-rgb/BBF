package com.bbf.pos;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.util.Base64;
import android.view.Window;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.webkit.WebViewAssetLoader;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_PERMISSIONS = 101;
    private static final int REQ_FILE_CHOOSER = 102;
    private static final String ACTION_USB_PERMISSION = "com.bbf.pos.USB_PERMISSION";

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private PermissionRequest pendingWebPermissionRequest;
    private byte[] pendingUsbBytes;
    private boolean isReceiverRegistered = false;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && ACTION_USB_PERMISSION.equals(intent.getAction())) {
                synchronized (this) {
                    UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && device != null) {
                        if (pendingUsbBytes != null) {
                            byte[] toSend = pendingUsbBytes;
                            pendingUsbBytes = null;
                            sendBytesToUsbPrinter(device, toSend);
                        }
                    } else {
                        Toast.makeText(MainActivity.this, "USB Printer permission denied", Toast.LENGTH_SHORT).show();
                    }
                }
            }
        }
    };

    @SuppressLint({"SetJavaScriptEnabled", "UnspecifiedRegisterReceiverFlag"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);

        try {
            try {
                IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(usbReceiver, filter, Context.RECEIVER_EXPORTED);
                } else {
                    registerReceiver(usbReceiver, filter);
                }
                isReceiverRegistered = true;
            } catch (Exception ignored) {}

            webView = new WebView(this);
            setContentView(webView);

            requestAllRuntimePermissions();

            WebSettings ws = webView.getSettings();
            ws.setJavaScriptEnabled(true);
            ws.setDomStorageEnabled(true);
            ws.setDatabaseEnabled(true);
            ws.setAllowFileAccess(true);
            ws.setAllowContentAccess(true);
            ws.setMediaPlaybackRequiresUserGesture(false);
            ws.setJavaScriptCanOpenWindowsAutomatically(true);
            ws.setSupportMultipleWindows(false);
            ws.setUseWideViewPort(true);
            ws.setLoadWithOverviewMode(true);
            ws.setBuiltInZoomControls(false);

            final WebViewAssetLoader assetLoader = new WebViewAssetLoader.Builder()
                    .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                    .build();

            webView.addJavascriptInterface(new AndroidPOSBridge(), "AndroidPOS");

            webView.setWebViewClient(new WebViewClient() {
                @Override
                public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    return assetLoader.shouldInterceptRequest(request.getUrl());
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri url = request.getUrl();
                    String scheme = url.getScheme() != null ? url.getScheme() : "";
                    if (scheme.equals("https") && "appassets.androidplatform.net".equals(url.getHost())) {
                        return false;
                    }
                    if (scheme.equals("mailto") || scheme.equals("tel") || scheme.equals("whatsapp")
                            || scheme.equals("upi") || url.toString().contains("wa.me")) {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, url));
                        } catch (Exception e) {
                            Toast.makeText(MainActivity.this, "App not found for link", Toast.LENGTH_SHORT).show();
                        }
                        return true;
                    }
                    return false;
                }
            });

            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public void onPermissionRequest(final PermissionRequest request) {
                    runOnUiThread(() -> {
                        if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.CAMERA)
                                != PackageManager.PERMISSION_GRANTED) {
                            pendingWebPermissionRequest = request;
                            ActivityCompat.requestPermissions(
                                    MainActivity.this,
                                    new String[]{Manifest.permission.CAMERA},
                                    REQ_PERMISSIONS
                            );
                        } else {
                            request.grant(request.getResources());
                        }
                    });
                }

                @Override
                public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                    if (MainActivity.this.filePathCallback != null) {
                        MainActivity.this.filePathCallback.onReceiveValue(null);
                    }
                    MainActivity.this.filePathCallback = filePathCallback;

                    Intent intent = fileChooserParams.createIntent();
                    try {
                        startActivityForResult(intent, REQ_FILE_CHOOSER);
                    } catch (Exception e) {
                        MainActivity.this.filePathCallback = null;
                        Toast.makeText(MainActivity.this, "File/Camera chooser error", Toast.LENGTH_SHORT).show();
                        return false;
                    }
                    return true;
                }
            });

            webView.setDownloadListener(new DownloadListener() {
                @Override
                public void onDownloadStart(String url, String userAgent, String contentDisposition, String mimeType, long contentLength) {
                    if (url.startsWith("blob:")) {
                        String js = "javascript:(function(){" +
                                "fetch('" + url + "').then(r=>r.blob()).then(b=>{" +
                                "var reader=new FileReader();" +
                                "reader.onloadend=function(){" +
                                "window.AndroidPOS.saveBase64File(reader.result, '" + (mimeType != null ? mimeType : "application/octet-stream") + "');" +
                                "};" +
                                "reader.readAsDataURL(b);" +
                                "});" +
                                "})()";
                        webView.evaluateJavascript(js, null);
                    } else if (url.startsWith("data:")) {
                        saveDataUrlToDownloads(url, mimeType);
                    } else {
                        try {
                            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                            String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
                            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                            if (dm != null) {
                                dm.enqueue(req);
                                Toast.makeText(MainActivity.this, "Downloading: " + fileName, Toast.LENGTH_SHORT).show();
                            }
                        } catch (Exception e) {
                            Toast.makeText(MainActivity.this, "Download failed", Toast.LENGTH_SHORT).show();
                        }
                    }
                }
            });

            webView.loadUrl("https://appassets.androidplatform.net/assets/index.html");
        } catch (Throwable t) {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            ScrollView scroll = new ScrollView(this);
            TextView tv = new TextView(this);
            tv.setText("BBF POS Startup Error:\n\n" + sw.toString());
            tv.setTextColor(Color.RED);
            tv.setPadding(32, 32, 32, 32);
            scroll.addView(tv);
            setContentView(scroll);
        }
    }

    private UsbDevice findConnectedUsbPrinter(UsbManager usbManager) {
        if (usbManager == null) return null;
        HashMap<String, UsbDevice> deviceList = usbManager.getDeviceList();
        for (UsbDevice device : deviceList.values()) {
            for (int i = 0; i < device.getInterfaceCount(); i++) {
                UsbInterface intf = device.getInterface(i);
                if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_PRINTER || deviceList.size() == 1) {
                    return device;
                }
            }
        }
        return null;
    }

    private boolean printBytesViaAndroidUsb(byte[] data) {
        UsbManager usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        UsbDevice printer = findConnectedUsbPrinter(usbManager);
        if (printer == null) {
            return false;
        }
        if (!usbManager.hasPermission(printer)) {
            pendingUsbBytes = data;
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0;
            Intent intent = new Intent(ACTION_USB_PERMISSION);
            intent.setPackage(getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(this, 0, intent, flags);
            usbManager.requestPermission(printer, pi);
            return true;
        }
        return sendBytesToUsbPrinter(printer, data);
    }

    private boolean sendBytesToUsbPrinter(UsbDevice device, byte[] data) {
        UsbManager usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        if (usbManager == null || device == null) return false;
        UsbInterface targetIntf = null;
        UsbEndpoint outEp = null;
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            for (int j = 0; j < intf.getEndpointCount(); j++) {
                UsbEndpoint ep = intf.getEndpoint(j);
                if (ep.getDirection() == UsbConstants.USB_DIR_OUT && ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    targetIntf = intf;
                    outEp = ep;
                    break;
                }
            }
            if (outEp != null) break;
        }
        if (targetIntf == null || outEp == null) return false;

        UsbDeviceConnection conn = usbManager.openDevice(device);
        if (conn == null) return false;
        if (!conn.claimInterface(targetIntf, true)) {
            conn.close();
            return false;
        }
        int offset = 0;
        while (offset < data.length) {
            int len = Math.min(4096, data.length - offset);
            int sent = conn.bulkTransfer(outEp, data, offset, len, 3000);
            if (sent < 0) break;
            offset += sent;
        }
        conn.releaseInterface(targetIntf);
        conn.close();
        Toast.makeText(this, "Printed directly on USB Thermal Printer", Toast.LENGTH_SHORT).show();
        return true;
    }

    private void saveDataUrlToDownloads(String dataUrl, String mimeType) {
        try {
            int commaIdx = dataUrl.indexOf(',');
            if (commaIdx == -1) return;
            String header = dataUrl.substring(0, commaIdx);
            String base64Part = dataUrl.substring(commaIdx + 1);
            byte[] data = Base64.decode(base64Part, Base64.DEFAULT);

            String ext = ".bin";
            if (header.contains("json") || (mimeType != null && mimeType.contains("json"))) ext = ".json";
            else if (header.contains("csv") || (mimeType != null && mimeType.contains("csv"))) ext = ".csv";
            else if (header.contains("html") || (mimeType != null && mimeType.contains("html"))) ext = ".html";
            else if (header.contains("pdf") || (mimeType != null && mimeType.contains("pdf"))) ext = ".pdf";

            String fileName = "BBF_POS_" + System.currentTimeMillis() + ext;
            File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!downloadsDir.exists()) downloadsDir.mkdirs();
            File outFile = new File(downloadsDir, fileName);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(data);
            }
            Toast.makeText(this, "Saved to Downloads/" + fileName, Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Save error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    public class AndroidPOSBridge {
        @JavascriptInterface
        public void requestPermissions(String perms) {
            runOnUiThread(MainActivity.this::requestAllRuntimePermissions);
        }

        @JavascriptInterface
        public void saveBase64File(String dataUrl, String mimeType) {
            runOnUiThread(() -> saveDataUrlToDownloads(dataUrl, mimeType));
        }

        @JavascriptInterface
        public boolean printEscPosBase64(String base64Bytes) {
            try {
                byte[] bytes = Base64.decode(base64Bytes, Base64.DEFAULT);
                return printBytesViaAndroidUsb(bytes);
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void printTcpEscPosBase64(String ip, int port, String base64Bytes) {
            new Thread(() -> {
                try {
                    byte[] bytes = Base64.decode(base64Bytes, Base64.DEFAULT);
                    try (Socket socket = new Socket()) {
                        socket.connect(new InetSocketAddress(ip, port), 3000);
                        OutputStream out = socket.getOutputStream();
                        out.write(bytes);
                        out.flush();
                    }
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "Printed on Wi-Fi Thermal Printer", Toast.LENGTH_SHORT).show());
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        boolean usbOk = false;
                        try {
                            byte[] bytes = Base64.decode(base64Bytes, Base64.DEFAULT);
                            usbOk = printBytesViaAndroidUsb(bytes);
                        } catch (Exception ignored) {}
                        if (!usbOk) {
                            Toast.makeText(MainActivity.this, "Printer offline, opening System Print", Toast.LENGTH_SHORT).show();
                            triggerWebViewPrint();
                        }
                    });
                }
            }).start();
        }

        @JavascriptInterface
        public boolean printUsbRaw(String plainText) {
            try {
                byte[] bytes = (plainText + "\n\n\n").getBytes(StandardCharsets.US_ASCII);
                return printBytesViaAndroidUsb(bytes);
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void printPage() {
            runOnUiThread(MainActivity.this::triggerWebViewPrint);
        }
    }

    private void triggerWebViewPrint() {
        PrintManager printManager = (PrintManager) getSystemService(Context.PRINT_SERVICE);
        if (printManager != null) {
            PrintDocumentAdapter adapter = webView.createPrintDocumentAdapter("BBF_POS_Receipt");
            printManager.print("BBF_POS_Print", adapter, new PrintAttributes.Builder().build());
        }
    }

    private void requestAllRuntimePermissions() {
        List<String> needed = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN);
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), REQ_PERMISSIONS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS && pendingWebPermissionRequest != null) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                pendingWebPermissionRequest.grant(pendingWebPermissionRequest.getResources());
            } else {
                pendingWebPermissionRequest.deny();
            }
            pendingWebPermissionRequest = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback == null) return;
            Uri[] results = null;
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                results = new Uri[]{data.getData()};
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (isReceiverRegistered) {
            try {
                unregisterReceiver(usbReceiver);
            } catch (Exception ignored) {}
            isReceiverRegistered = false;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
