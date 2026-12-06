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
import java.util.Calendar;
import java.util.Locale;

public class MainActivity extends BridgeActivity {
    private Handler handler = new Handler(Looper.getMainLooper());
    private boolean dernierEtatSilencieux = false;
    private Location positionTempsReel = null;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getBridge() != null && getBridge().getWebView() != null) {
            getBridge().getWebView().addJavascriptInterface(new SilentBridge(this), "AndroidSilent");
        }
        verifierPermissions();
        demarrerSurveillanceContinue();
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

    private void demarrerSurveillanceContinue() {
        try {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
                LocationListener listener = new LocationListener() {
                    @Override
                    public void onLocationChanged(Location loc) {
                        positionTempsReel = loc;
                        verifierReglesAuto();
                    }
                    @Override public void onStatusChanged(String p, int s, Bundle e) {}
                    @Override public void onProviderEnabled(String p) {}
                    @Override public void onProviderDisabled(String p) {}
                };
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 5000, 5, listener, Looper.getMainLooper());
                }
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000, 5, listener, Looper.getMainLooper());
                }
            }
        } catch (Exception ignored) {}

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                verifierReglesAuto();
                handler.postDelayed(this, 8000);
            }
        }, 4000);
    }

    private void appliquerSilencieux(boolean silencieux, String raison) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && nm != null && !nm.isNotificationPolicyAccessGranted()) {
            return;
        }
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            int modeVoulu = silencieux ? AudioManager.RINGER_MODE_SILENT : AudioManager.RINGER_MODE_NORMAL;
            if (am.getRingerMode() != modeVoulu) {
                am.setRingerMode(modeVoulu);
            }
        }
        if (dernierEtatSilencieux != silencieux) {
            dernierEtatSilencieux = silencieux;
            final String safeRaison = raison.replace("'", " ");
            final String js = "if(window.onServiceStatus) window.onServiceStatus(" + silencieux + ", '" + safeRaison + "');";
            runOnUiThread(() -> {
                if (getBridge() != null && getBridge().getWebView() != null) {
                    getBridge().getWebView().evaluateJavascript(js, null);
                }
            });
        }
    }

    private Location obtenirPositionActuelle() {
        if (positionTempsReel != null) return positionTempsReel;
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return null;
        Location loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
        if (loc == null) loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
        return loc;
    }

    private void verifierReglesAuto() {
        SharedPreferences prefs = getSharedPreferences("MasjidPrefs", MODE_PRIVATE);
        String jsonStr = prefs.getString("config", "");
        if (jsonStr.isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(jsonStr);
            int rayon = obj.optInt("rayon", 20);
            JSONArray arr = obj.getJSONArray("mosquees");
            Calendar cal = Calendar.getInstance();
            int minActuelles = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
            Location maLoc = obtenirPositionActuelle();

            boolean aUnGpsValide = false;
            boolean dansUneMosquee = false;
            String nomMosqueeProche = "";
            float distProche = 0;

            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.getJSONObject(i);
                double lat = m.optDouble("lat", 0.0);
                double lon = m.optDouble("lon", 0.0);
                if (maLoc != null && (lat != 0.0 || lon != 0.0)) {
                    aUnGpsValide = true;
                    float[] res = new float[1];
                    Location.distanceBetween(maLoc.getLatitude(), maLoc.getLongitude(), lat, lon, res);
                    if (res[0] <= rayon) {
                        dansUneMosquee = true;
                        nomMosqueeProche = m.getString("nom");
                        distProche = res[0];
                        break;
                    }
                }
            }

            // 1. Priorite absolue au GPS : hors du rayon = sonnerie normale immediate
            if (aUnGpsValide) {
                if (dansUneMosquee) {
                    appliquerSilencieux(true, nomMosqueeProche + " (" + Math.round(distProche) + "m)");
                } else {
                    appliquerSilencieux(false, "");
                }
                return;
            }

            // 2. Secours par heure de priere uniquement si le GPS est desactive
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.getJSONObject(i);
                String nom = m.getString("nom");
                JSONObject h = m.optJSONObject("heures");
                if (h != null) {
                    String[] prieres = {"fajr", "dhuhr", "asr", "maghrib", "isha"};
                    for (String p : prieres) {
                        String hhmm = h.optString(p, "");
                        if (hhmm.contains(":")) {
                            String[] parts = hhmm.split(":");
                            int deb = Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
                            if (minActuelles >= deb && minActuelles <= deb + 20) {
                                appliquerSilencieux(true, "Heure " + p.toUpperCase() + " - " + nom);
                                return;
                            }
                        }
                    }
                }
            }
            appliquerSilencieux(false, "");
        } catch (Exception ignored) {
        }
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

        @JavascriptInterface
        public void syncConfig(String json) {
            getSharedPreferences("MasjidPrefs", MODE_PRIVATE).edit().putString("config", json).apply();
            verifierReglesAuto();
        }

        @JavascriptInterface
        public void setSilent(boolean silent) {
            appliquerSilencieux(silent, "Commande Vocale");
        }

        @JavascriptInterface
        public String getLastLocation() {
            Location l = obtenirPositionActuelle();
            return (l != null) ? (l.getLatitude() + "," + l.getLongitude()) : "0,0";
        }

        @JavascriptInterface
        public void startVoiceRecognition() {
            lancerMicroDirect();
        }
    }
}
