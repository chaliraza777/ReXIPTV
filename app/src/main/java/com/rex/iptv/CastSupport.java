package com.rex.iptv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.net.Uri;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;
import androidx.mediarouter.media.MediaRouteSelector;
import androidx.mediarouter.media.MediaRouter;
import com.google.android.gms.cast.MediaInfo;
import com.google.android.gms.cast.MediaLoadRequestData;
import com.google.android.gms.cast.MediaMetadata;
import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.cast.framework.CastSession;
import com.google.android.gms.cast.framework.SessionManager;
import com.google.android.gms.cast.framework.SessionManagerListener;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.common.images.WebImage;
import java.util.ArrayList;
import java.util.List;

/**
 * Chromecast sender (Google Cast framework, default media receiver).
 * Discovery uses MediaRouter with the Cast merged selector and a ReX-styled
 * device picker; playback is handed to RemoteMediaClient with the stream
 * URL, title/poster metadata and the resume position. Every entry point is
 * guarded: devices without Google Play services get an honest message
 * instead of a crash.
 */
public class CastSupport {
    public interface Listener {
        void onCastConnected(String deviceName);
        void onCastDisconnected();
        void onCastMessage(String message);
    }
    public static class Request {
        public String url="", title="", subtitle="", poster="", kind="live";
        public long positionMs=0, durationMs=0;
    }

    private final Context appContext;
    private final Listener listener;
    private CastContext castContext;
    private MediaRouter router;
    private MediaRouteSelector selector;
    private Request pending;
    private boolean listenerRegistered=false;

    private final SessionManagerListener<CastSession> sessionListener =
        new SessionManagerListener<CastSession>() {
            public void onSessionStarting(CastSession s) {
                listener.onCastMessage("Connecting to Chromecast…");
            }
            public void onSessionStarted(CastSession s, String sessionId) { connected(s); }
            public void onSessionStartFailed(CastSession s, int error) {
                listener.onCastMessage("Chromecast connection failed");
            }
            public void onSessionEnding(CastSession s) {}
            public void onSessionEnded(CastSession s, int error) { listener.onCastDisconnected(); }
            public void onSessionResuming(CastSession s, String sessionId) {}
            public void onSessionResumed(CastSession s, boolean wasSuspended) { connected(s); }
            public void onSessionResumeFailed(CastSession s, int error) {
                listener.onCastMessage("Chromecast connection failed");
            }
            public void onSessionSuspended(CastSession s, int reason) {}
        };

    public CastSupport(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    /** Returns false when Cast is unavailable (no Play services etc.). */
    public boolean init() {
        if (castContext != null) return true;
        try {
            castContext = CastContext.getSharedInstance(appContext);
            selector = castContext.getMergedSelector();
            router = MediaRouter.getInstance(appContext);
            SessionManager sm = castContext.getSessionManager();
            if (sm != null && !listenerRegistered) {
                sm.addSessionManagerListener(sessionListener, CastSession.class);
                listenerRegistered = true;
            }
            return true;
        } catch (Throwable t) {
            castContext = null;
            return false;
        }
    }

    public boolean isConnected() {
        try {
            return castContext != null
                && castContext.getSessionManager().getCurrentCastSession() != null
                && castContext.getSessionManager().getCurrentCastSession().isConnected();
        } catch (Throwable t) { return false; }
    }

    public String deviceName() {
        try {
            CastSession s = castContext.getSessionManager().getCurrentCastSession();
            if (s != null && s.getCastDevice() != null)
                return s.getCastDevice().getFriendlyName();
        } catch (Throwable ignored) {}
        return "Chromecast";
    }

    private void connected(CastSession session) {
        String name = "Chromecast";
        try {
            if (session != null && session.getCastDevice() != null)
                name = session.getCastDevice().getFriendlyName();
        } catch (Throwable ignored) {}
        listener.onCastConnected(name);
        if (pending != null) { Request r = pending; pending = null; load(r); }
    }

    /** Send (or queue until the session starts) a stream to the TV. */
    public void load(Request request) {
        if (request == null || request.url == null || request.url.trim().isEmpty()) {
            listener.onCastMessage("This stream link is empty");
            return;
        }
        if (!init()) {
            listener.onCastMessage("Chromecast is not available on this device");
            return;
        }
        pending = request;
        if (isConnected()) { pending = null; doLoad(request); }
    }

    private void doLoad(Request request) {
        try {
            CastSession session = castContext.getSessionManager().getCurrentCastSession();
            RemoteMediaClient client = session == null ? null : session.getRemoteMediaClient();
            if (client == null) { pending = request; return; }
            String castUrl = Core.castUrl(request.url);
            boolean live = "live".equals(request.kind);
            int mediaType = "movie".equals(request.kind) ? MediaMetadata.MEDIA_TYPE_MOVIE
                : ("episode".equals(request.kind) || "series".equals(request.kind))
                    ? MediaMetadata.MEDIA_TYPE_TV_SHOW : MediaMetadata.MEDIA_TYPE_GENERIC;
            MediaMetadata metadata = new MediaMetadata(mediaType);
            metadata.putString(MediaMetadata.KEY_TITLE,
                request.title == null || request.title.isEmpty() ? "ReX IPTV" : request.title);
            if (request.subtitle != null && !request.subtitle.isEmpty())
                metadata.putString(MediaMetadata.KEY_SUBTITLE, request.subtitle);
            String poster = Core.normalizeLogoUrl(request.poster);
            if (!poster.isEmpty()) {
                try { metadata.addImage(new WebImage(Uri.parse(poster))); }
                catch (Throwable ignored) {}
            }
            MediaInfo.Builder info = new MediaInfo.Builder(castUrl)
                .setStreamType(live ? MediaInfo.STREAM_TYPE_LIVE : MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(Core.castContentType(castUrl))
                .setMetadata(metadata);
            if (!live && request.durationMs > 0) info.setStreamDuration(request.durationMs);
            MediaLoadRequestData data = new MediaLoadRequestData.Builder()
                .setMediaInfo(info.build())
                .setAutoplay(true)
                .setCurrentTime(live ? 0 : Math.max(0, request.positionMs))
                .build();
            client.load(data).setResultCallback(result -> {
                if (result != null && result.getStatus() != null
                        && !result.getStatus().isSuccess()) {
                    listener.onCastMessage(
                        "The TV could not play this stream format");
                }
            });
            listener.onCastMessage("Playing on " + deviceName());
        } catch (Throwable t) {
            listener.onCastMessage("Chromecast playback could not start");
        }
    }

    public void stop() {
        try {
            if (castContext != null)
                castContext.getSessionManager().endCurrentSession(true);
        } catch (Throwable ignored) {}
        pending = null;
    }

    public void release() {
        try {
            if (castContext != null && listenerRegistered)
                castContext.getSessionManager()
                    .removeSessionManagerListener(sessionListener, CastSession.class);
        } catch (Throwable ignored) {}
        listenerRegistered = false;
    }

    /**
     * Device picker: live discovery while the dialog is open. Tapping a
     * device selects its route; the session listener then loads the
     * pending stream. When already connected, offers Play on TV / Stop.
     */
    public void showPicker(Activity activity, Request request) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (!init()) {
            listener.onCastMessage("Chromecast is not available on this device");
            return;
        }
        pending = request;
        if (isConnected()) {
            new AlertDialog.Builder(activity, R.style.Theme_ReX_Dialog)
                .setTitle("Chromecast")
                .setMessage("Connected to " + deviceName())
                .setPositiveButton("Play on TV", (d, w) -> load(request))
                .setNegativeButton("Stop casting", (d, w) -> stop())
                .setNeutralButton("Close", null)
                .show();
            return;
        }
        ListView list = new ListView(activity);
        TextView empty = new TextView(activity);
        empty.setText("Searching for Chromecast devices…\n"
            + "Make sure the TV and phone are on the same Wi-Fi.");
        empty.setTextColor(0xFFB8BCC4);
        empty.setPadding(48, 36, 48, 36);
        list.setEmptyView(empty);
        final List<MediaRouter.RouteInfo> routes = new ArrayList<>();
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(
            activity, android.R.layout.simple_list_item_1, new ArrayList<>());
        list.setAdapter(adapter);
        Runnable refresh = () -> {
            routes.clear();
            List<String> names = new ArrayList<>();
            try {
                for (MediaRouter.RouteInfo route : router.getRoutes()) {
                    if (route == null || route.isDefaultOrBluetooth()) continue;
                    if (selector != null && !route.matchesSelector(selector)) continue;
                    routes.add(route);
                    String desc = route.getDescription();
                    names.add(route.getName()
                        + (desc == null || desc.isEmpty() ? "" : "\n" + desc));
                }
            } catch (Throwable ignored) {}
            adapter.clear();
            adapter.addAll(names);
            adapter.notifyDataSetChanged();
        };
        MediaRouter.Callback callback = new MediaRouter.Callback() {
            public void onRouteAdded(MediaRouter r, MediaRouter.RouteInfo route) { refresh.run(); }
            public void onRouteChanged(MediaRouter r, MediaRouter.RouteInfo route) { refresh.run(); }
            public void onRouteRemoved(MediaRouter r, MediaRouter.RouteInfo route) { refresh.run(); }
        };
        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.Theme_ReX_Dialog)
            .setTitle("Cast to TV")
            .setView(list)
            .setNegativeButton("Close", null)
            .create();
        dialog.setOnDismissListener(d -> {
            try { router.removeCallback(callback); } catch (Throwable ignored) {}
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= routes.size()) return;
            MediaRouter.RouteInfo route = routes.get(position);
            dialog.dismiss();
            listener.onCastMessage("Connecting to " + route.getName() + "…");
            try { router.selectRoute(route); }
            catch (Throwable t) {
                listener.onCastMessage("Chromecast connection failed");
            }
        });
        try {
            router.addCallback(selector, callback,
                MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY
                    | MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN);
        } catch (Throwable ignored) {}
        refresh.run();
        try { dialog.show(); } catch (Throwable ignored) {}
    }
}
