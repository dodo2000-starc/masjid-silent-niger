package com.niger.masjidsilent;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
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
import android.os.IBinder;
import android.os.Looper;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Calendar;

public class MosqueeService extends Service implements LocationListener {
    private static final String CHANNEL_ID = "MasjidSilentChannel";
    private Handler handler = new Handler(Looper.getMainLooper());
    private Location positionActuelle = null;

    @Override
    public void onCreate() {
        super.onCreate();
        creerCanalNotification();
        startForeground(1, construireNotification("Surveillance GPS & Prières active 24h/24"));
        demarrerCapteurGPS();
        demarrerBoucle();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        demarrerCapteurGPS();
        evaluerPositionEtHeure();
        return START_STICKY;
    }

    private void creerCanalNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Surveillance Mosquée", NotificationManager.IMPORTANCE_LOW);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        }
    }

    private Notification construireNotification(String texte) {
        Intent notificationIntent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, notificationIntent, PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("🕌 Masjid Silent Niger")
                .setContentText(texte)
                .setSmallIcon(android.R.drawable.ic_lock_silent_mode)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build();
    }

    private void majNotification(String texte) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(1, construireNotification(texte));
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
                        if (lm.isProviderEnabled(provider)) {
                            lm.requestLocationUpdates(provider, 2000, 1, this, Looper.getMainLooper());
                        }
                    } catch (Exception ignored) {}
                }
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

    private void demarrerBoucle() {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                demarrerCapteurGPS();
                evaluerPositionEtHeure();
                handler.postDelayed(this, 8000);
            }
        }, 5000);
    }

    private void appliquerMode(boolean silencieux, String info) {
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
        majNotification(silencieux ? ("🔕 Silencieux : " + info) : ("🔊 Normal • " + info));
        Intent broadcast = new Intent("MASJID_STATUS_UPDATE");
        broadcast.putExtra("silencieux", silencieux);
        broadcast.putExtra("info", info);
        sendBroadcast(broadcast);
    }

    private void evaluerPositionEtHeure() {
        SharedPreferences prefs = getSharedPreferences("MasjidPrefs", MODE_PRIVATE);
        String jsonStr = prefs.getString("config", "");
        if (jsonStr.isEmpty()) { appliquerMode(false, "Aucune mosquée configurée"); return; }
        try {
            JSONObject obj = new JSONObject(jsonStr);
            int rayon = obj.optInt("rayon", 25);
            JSONArray arr = obj.getJSONArray("mosquees");
            if (arr.length() == 0) { appliquerMode(false, "Aucune mosquée configurée"); return; }

            Calendar cal = Calendar.getInstance();
            int minActuelles = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
            String infoProche = "Hors créneau ou hors mosquée";

            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.getJSONObject(i);
                String nom = m.getString("nom");
                double lat = m.optDouble("lat", 0.0);
                double lon = m.optDouble("lon", 0.0);

                // 1. Verifie si l'heure actuelle correspond a l'une des 5 prieres (fenetre 20 min)
                String priereActive = null;
                JSONObject h = m.optJSONObject("heures");
                if (h != null) {
                    for (String p : new String[]{"fajr", "dhuhr", "asr", "maghrib", "isha"}) {
                        String hhmm = h.optString(p, "");
                        if (hhmm.contains(":")) {
                            String[] parts = hhmm.split(":");
                            int deb = Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
                            if (minActuelles >= deb && minActuelles <= deb + 20) {
                                priereActive = p.toUpperCase();
                                break;
                            }
                        }
                    }
                }

                // 2. Verifie la position GPS
                boolean dansRayon = false;
                float dist = -1;
                if (positionActuelle != null && (lat != 0.0 || lon != 0.0)) {
                    float[] res = new float[1];
                    Location.distanceBetween(positionActuelle.getLatitude(), positionActuelle.getLongitude(), lat, lon, res);
                    dist = res[0];
                    dansRayon = (dist <= rayon);
                    infoProche = nom + " (" + Math.round(dist) + "m / " + rayon + "m)";
                }

                // Regle combinee : Dans le rayon GPS ET a l'heure de la priere
                if (dansRayon && priereActive != null) {
                    appliquerMode(true, priereActive + " • " + nom + " (" + Math.round(dist) + "m)");
                    return;
                }
            }

            appliquerMode(false, infoProche);
        } catch (Exception ignored) {}
    }
    @Override
    public IBinder onBind(Intent intent) { return null; }
}