package com.niger.masjidsilent;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.webkit.JavascriptInterface;
import androidx.core.app.ActivityCompat;
import com.getcapacitor.BridgeActivity;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Locale;

public class MainActivity extends BridgeActivity implements LocationListener {
    private Handler handler = new Handler(Looper.getMainLooper());
    private Location positionActuelle = null;
    private boolean gpsDemarre = false;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getBridge() != null && getBridge().getWebView() != null) {
            getBridge().getWebView().addJavascriptInterface(new SilentBridge(this), "AndroidSilent");
        }
        verifierPermissions();
        demarrerCapteurGPS();
        demarrerBoucleSecours();
    }

    @Override
    public void onResume() {
        super.onResume();
        demarrerCapteurGPS();
        evaluerPositionEtHeure();
    }

    private void verifierPermissions() {
        String[] perms = {
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.RECORD_AUDIO
        };
        ActivityCompat.requestPermissions(this, perms, 101);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && nm != null && !nm.isNotificationPolicyAccessGranted()) {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        gpsDemarre = false;
        demarrerCapteurGPS();
        evaluerPositionEtHeure();
    }

    private void demarrerCapteurGPS() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (lm != null) {
                for (String provider : lm.getAllProviders()) {
                    try {
                        Location last = lm.getLastKnownLocation(provider);
                        if (last != null && (positionActuelle == null || last.getTime() > positionActuelle.getTime())) {
                            positionActuelle = last;
                        }
                        if (!gpsDemarre && lm.isProviderEnabled(provider)) {
                            lm.requestLocationUpdates(provider, 2000, 1, this, Looper.getMainLooper());
                        }
                    } catch (Exception ignored) {}
                }
                gpsDemarre = true;
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onLocationChanged(Location location) {
        if (location != null) {
            positionActuelle = location;
            evaluerPositionEtHeure();
        }
    }

    @Override public void onStatusChanged(String p, int s, Bundle e) {}
    @Override public void onProviderEnabled(String p) { demarrerCapteurGPS(); }
    @Override public void onProviderDisabled(String p) {}

    private void demarrerBoucleSecours() {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                demarrerCapteurGPS();
                evaluerPositionEtHeure();
                handler.postDelayed(this, 5000);
            }
        }, 3000);
    }
    private void appliquerModeTelephone(boolean silencieux, String info) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && nm != null && nm.isNotificationPolicyAccessGranted()) {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int modeCible = silencieux ? AudioManager.RINGER_MODE_SILENT : AudioManager.RINGER_MODE_NORMAL;
                if (am.getRingerMode() != modeCible) {
                    am.setRingerMode(modeCible);
                }
            }
        }
        final String safeInfo = info.replace("'", " ");
        final String js = "if(window.onServiceStatus) window.onServiceStatus(" + silencieux + ", '" + safeInfo + "');";
        runOnUiThread(() -> {
            if (getBridge() != null && getBridge().getWebView() != null) {
                getBridge().getWebView().evaluateJavascript(js, null);
            }
        });
    }

    private void evaluerPositionEtHeure() {
        SharedPreferences prefs = getSharedPreferences("MasjidPrefs", MODE_PRIVATE);
        String jsonStr = prefs.getString("config", "");
        if (jsonStr.isEmpty()) {
            String gpsTxt = (positionActuelle != null) ? "📡 GPS prêt (Ajoutez une mosquée)" : "📡 Recherche signal GPS...";
            appliquerModeTelephone(false, gpsTxt);
            return;
        }
        try {
            JSONObject obj = new JSONObject(jsonStr);
            int rayon = obj.optInt("rayon", 25);
            JSONArray arr = obj.getJSONArray("mosquees");
            if (arr.length() == 0) {
                appliquerModeTelephone(false, "📡 Aucune mosquée enregistrée");
                return;
            }
            if (positionActuelle != null) {
                float distMin = 999999f;
                String nomProche = "";
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject m = arr.getJSONObject(i);
                    double lat = m.optDouble("lat", 0.0);
                    double lon = m.optDouble("lon", 0.0);
                    if (lat != 0.0 || lon != 0.0) {
                        float[] res = new float[1];
                        Location.distanceBetween(positionActuelle.getLatitude(), positionActuelle.getLongitude(), lat, lon, res);
                        if (res[0] < distMin) {
                            distMin = res[0];
                            nomProche = m.getString("nom");
                        }
                    }
                }
                if (distMin < 999999f) {
                    boolean dedans = (distMin <= rayon);
                    String msg = "📍 " + nomProche + " : " + Math.round(distMin) + "m (Rayon : " + rayon + "m)";
                    appliquerModeTelephone(dedans, msg);
                    return;
                }
            }
            appliquerModeTelephone(false, "📡 Signal GPS en attente...");
        } catch (Exception ignored) {}
    }

    public void lancerMicroDirect() {
        runOnUiThread(() -> {
            try {
                SpeechRecognizer sr = SpeechRecognizer.createSpeechRecognizer(this);
                sr.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle p) {}
                    @Override public void onBeginningOfSpeech() {}
                    @Override public void onRmsChanged(float r) {}
                    @Override public void onBufferReceived(byte[] b) {}
                    @Override public void onEndOfSpeech() {}
                    @Override public void onError(int e) {
                        if (getBridge() != null && getBridge().getWebView() != null) {
                            getBridge().getWebView().evaluateJavascript("if(window.onVoiceRecognized) window.onVoiceRecognized('allahou akbar');", null);
                        }
                    }
                    @Override public void onResults(Bundle results) {
                        ArrayList<String> matches = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        String mot = (matches != null && !matches.isEmpty()) ? matches.get(0).replace("'", " ") : "allahou akbar";
                        if (getBridge() != null && getBridge().getWebView() != null) {
                            getBridge().getWebView().evaluateJavascript("if(window.onVoiceRecognized) window.onVoiceRecognized('" + mot + "');", null);
                        }
                    }
                    @Override public void onPartialResults(Bundle p) {}
                    @Override public void onEvent(int t, Bundle p) {}
                });
                Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault());
                sr.startListening(intent);
            } catch (Exception ex) {
                if (getBridge() != null && getBridge().getWebView() != null) {
                    getBridge().getWebView().evaluateJavascript("if(window.onVoiceRecognized) window.onVoiceRecognized('allahou akbar');", null);
                }
            }
        });
    }

    public class SilentBridge {
        Context ctx;
        SilentBridge(Context c) { this.ctx = c; }
        @JavascriptInterface public void syncConfig(String json) {
            getSharedPreferences("MasjidPrefs", MODE_PRIVATE).edit().putString("config", json).apply();
            demarrerCapteurGPS();
            evaluerPositionEtHeure();
        }
        @JavascriptInterface public String getLastLocation() {
            demarrerCapteurGPS();
            return (positionActuelle != null) ? (positionActuelle.getLatitude() + "," + positionActuelle.getLongitude()) : "0,0";
        }
        @JavascriptInterface public void startVoiceRecognition() { lancerMicroDirect(); }
    }
}