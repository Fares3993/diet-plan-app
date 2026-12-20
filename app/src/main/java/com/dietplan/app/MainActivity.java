package com.dietplan.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.credentials.ClearCredentialStateRequest;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.ClearCredentialException;
import androidx.credentials.exceptions.GetCredentialCancellationException;
import androidx.credentials.exceptions.GetCredentialException;

import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.GoogleAuthProvider;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private WebView web;
    private FirebaseAuth auth;
    private FirebaseFirestore db;
    private CredentialManager credentials;
    private ListenerRegistration userListener, sharedListener;
    private final Executor bg = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        auth = FirebaseAuth.getInstance();
        db = FirebaseFirestore.getInstance(); // offline copy on the phone, uploads when online
        credentials = CredentialManager.create(this);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Bridge(), "Android");
        setContentView(web);
        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    private void js(String code) {
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    private static String q(String s) {
        return s == null ? "null" : JSONObject.quote(s);
    }

    private boolean isAdmin(FirebaseUser u) {
        return u != null && u.getEmail() != null
                && u.getEmail().equalsIgnoreCase(getString(R.string.admin_email));
    }

    /** Tells the page who is signed in and starts listening to that user's data and the shared items. */
    private void announce() {
        FirebaseUser u = auth.getCurrentUser();
        if (userListener != null) { userListener.remove(); userListener = null; }
        if (u == null) { js("onAuth(null)"); return; }
        js("onAuth({uid:" + q(u.getUid()) + ",email:" + q(u.getEmail()) + ",admin:" + isAdmin(u) + "})");

        userListener = userDoc(u).addSnapshotListener(MetadataChanges.INCLUDE, (snap, err) -> {
            if (err != null || snap == null) return;
            boolean pending = snap.getMetadata().hasPendingWrites();
            boolean cache = snap.getMetadata().isFromCache();
            if (!snap.exists()) { js("onRemote(null,0,false," + cache + ")"); return; }
            Long at = snap.getLong("at");
            js("onRemote(" + q(snap.getString("json")) + "," + (at == null ? 0 : at) + "," + pending + "," + cache + ")");
        });
    }

    /** Shared catalog (admin's items, diets and meals) is public: listen once, for guests and signed-in users alike. */
    private void attachShared() {
        if (sharedListener != null) return;
        sharedListener = db.document("shared/catalog").addSnapshotListener((snap, err) -> {
            if (err != null || snap == null || !snap.exists()) return;
            js("onShared(" + q(snap.getString("json")) + ")");
        });
    }

    /** Asks Firestore for the latest app version; the page shows a button if it is newer than this install. */
    private void checkUpdate() {
        db.document("app/version").get().addOnSuccessListener(snap -> {
            if (!snap.exists()) return;
            Long code = snap.getLong("code");
            String url = snap.getString("url");
            js("onVersion(" + (code == null ? 0 : code) + "," + q(url) + "," + q(snap.getString("notes")) + "," + BuildConfig.VERSION_CODE + ")");
            if (code != null && url != null && code > BuildConfig.VERSION_CODE)
                js("onUpdate(" + q(url) + "," + q(snap.getString("notes")) + ")");
        });
    }

    private DocumentReference userDoc(FirebaseUser u) {
        return db.document("users/" + u.getUid());
    }

    private void signIn() {
        int id = getResources().getIdentifier("default_web_client_id", "string", getPackageName());
        if (id == 0) { js("onAuthError('تسجيل الدخول بجوجل لسه مش متفعل في Firebase.')"); return; }
        GetSignInWithGoogleOption option = new GetSignInWithGoogleOption.Builder(getString(id)).build();
        GetCredentialRequest request = new GetCredentialRequest.Builder().addCredentialOption(option).build();
        credentials.getCredentialAsync(this, request, null, bg,
                new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                    @Override
                    public void onResult(GetCredentialResponse result) {
                        Credential c = result.getCredential();
                        if (!(c instanceof CustomCredential)
                                || !GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(c.getType())) {
                            js("onAuthError('تسجيل الدخول ما نجحش.')");
                            return;
                        }
                        String token = GoogleIdTokenCredential.createFrom(c.getData()).getIdToken();
                        auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null))
                                .addOnSuccessListener(r -> announce())
                                .addOnFailureListener(e -> js("onAuthError(" + q("تسجيل الدخول ما نجحش: " + e.getMessage()) + ")"));
                    }

                    @Override
                    public void onError(GetCredentialException e) {
                        if (e instanceof GetCredentialCancellationException) js("onAuthError('اتلغى تسجيل الدخول. لو اخترت الحساب وظهرت الرسالة دي ابعتها للمطور.')");
                        else js("onAuthError(" + q("تسجيل الدخول ما نجحش: " + e.getMessage()) + ")");
                    }
                });
    }

    private void signOut() {
        auth.signOut();
        credentials.clearCredentialStateAsync(new ClearCredentialStateRequest(), null, bg,
                new CredentialManagerCallback<Void, ClearCredentialException>() {
                    @Override public void onResult(Void r) {}
                    @Override public void onError(ClearCredentialException e) {}
                });
        announce();
    }

    class Bridge {
        @JavascriptInterface public void ready() {
            runOnUiThread(() -> { attachShared(); announce(); checkUpdate(); });
        }
        @JavascriptInterface public void signIn() { runOnUiThread(MainActivity.this::signIn); }
        @JavascriptInterface public void signOut() { runOnUiThread(MainActivity.this::signOut); }

        /** The user's own data. Firestore keeps it on the phone at once and uploads when online. */
        @JavascriptInterface
        public void save(String json, double at) {
            FirebaseUser u = auth.getCurrentUser();
            if (u == null) return;
            final long stamp = (long) at;
            Map<String, Object> d = new HashMap<>();
            d.put("json", json);
            d.put("at", stamp);
            userDoc(u).set(d).addOnSuccessListener(v -> js("onSaved(" + stamp + ")"));
        }

        /** Items added by the admin, shown to every user. The security rules reject this for anyone else. */
        @JavascriptInterface
        public void saveShared(String json) {
            FirebaseUser u = auth.getCurrentUser();
            if (!isAdmin(u)) return;
            Map<String, Object> d = new HashMap<>();
            d.put("json", json);
            d.put("at", System.currentTimeMillis());
            db.document("shared/catalog").set(d).addOnSuccessListener(v -> js("onSharedSaved()"));
        }

        /** Admin only: publishes a new APK link and raises app/version.code by one, in one transaction. */
        @JavascriptInterface
        public void publishUpdate(String url, String notes) {
            FirebaseUser u = auth.getCurrentUser();
            if (!isAdmin(u)) return;
            DocumentReference ref = db.document("app/version");
            db.runTransaction(tr -> {
                DocumentSnapshot cur = tr.get(ref);
                Long c = cur.exists() ? cur.getLong("code") : null;
                if (url.equals(cur.getString("url")))
                    throw new FirebaseFirestoreException("same", FirebaseFirestoreException.Code.ABORTED);
                long next = (c == null ? BuildConfig.VERSION_CODE : c) + 1;
                Map<String, Object> d = new HashMap<>();
                d.put("code", next);
                d.put("url", url);
                d.put("notes", notes == null || notes.isEmpty() ? null : notes);
                tr.set(ref, d);
                return next;
            }).addOnSuccessListener(next -> {
                js("onPublished(" + next + ")");
                checkUpdate();
            }).addOnFailureListener(e -> {
                String m = e.getMessage() != null && e.getMessage().contains("same") ? "اللينك ده متنشر قبل كده."
                        : e.getMessage() != null && e.getMessage().contains("PERMISSION") ? "Firestore رافض. لازم تحدّث الرولز الأول."
                        : "النشر ما نجحش. اتأكد إنك متصل بالنت.";
                js("onPublishError(" + q(m) + ")");
            });
        }

        @JavascriptInterface
        public void openUrl(String url) {
            runOnUiThread(() -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))));
        }

        @JavascriptInterface
        public void copy(String text) {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("diet", text));
        }
    }
}
