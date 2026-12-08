package net.kdt.pojavlaunch.browse;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import net.kdt.pojavlaunch.PojavApplication;
import net.kdt.pojavlaunch.R;
import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.fragments.SearchModFragment;
import net.kdt.pojavlaunch.value.launcherprofiles.LauncherProfiles;
import net.kdt.pojavlaunch.value.launcherprofiles.MinecraftProfile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Search and install mods, shaders and resource packs from Modrinth into the selected profile's
 * game folder. Modpacks open the existing modpack browser (it creates a new profile).
 */
public class ContentBrowserFragment extends Fragment {
    public static final String TAG = "CONTENT_BROWSER_FRAGMENT";
    private static final String API = "https://api.modrinth.com/v2/";
    private static final String UA = "DuotoneLauncher/1.0";
    private static final String[] TYPES = {"mod", "modpack", "shader", "resourcepack"};
    private static final String[] LABELS = {"Mods", "Modpacks", "Shaders", "Resource packs"};
    private static final String[] FOLDERS = {"mods", null, "shaderpacks", "resourcepacks"};

    private static final class Hit {
        String id;
        String title;
        String desc;
        long downloads;
        int state; // 0 install, 1 busy, 2 done
    }

    private final List<Hit> mHits = new ArrayList<>();
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final List<TextView> mChips = new ArrayList<>();
    private Adapter mAdapter;
    private EditText mQuery;
    private TextView mTarget;
    private TextView mEmpty;
    private int mType = 0;
    private int mSeq;
    private String mMcVersion;
    private String mLoader;
    private File mGameDir;
    private final Runnable mSearch = this::search;

    public ContentBrowserFragment() {
        super(R.layout.fragment_content_browser);
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        mQuery = view.findViewById(R.id.browse_query);
        mTarget = view.findViewById(R.id.browse_target);
        mEmpty = view.findViewById(R.id.browse_empty);
        LinearLayout chips = view.findViewById(R.id.browse_chips);
        RecyclerView list = view.findViewById(R.id.browse_list);
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        mAdapter = new Adapter();
        list.setAdapter(mAdapter);

        for (int i = 0; i < LABELS.length; i++) {
            final int type = i;
            TextView c = new TextView(requireContext());
            c.setText(LABELS[i]);
            c.setTextSize(14);
            c.setPadding(dp(16), dp(9), dp(16), dp(9));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(8));
            c.setLayoutParams(lp);
            c.setOnClickListener(v -> {
                if (type == 1) {
                    // Modpacks: the existing modpack browser (creates a new profile)
                    Tools.swapFragment(requireActivity(), SearchModFragment.class, SearchModFragment.TAG, null);
                    return;
                }
                mType = type;
                styleChips();
                search();
            });
            chips.addView(c);
            mChips.add(c);
        }
        styleChips();

        mQuery.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override
            public void afterTextChanged(Editable s) {
                mMain.removeCallbacks(mSearch);
                mMain.postDelayed(mSearch, 450);
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        resolveProfile();
        search();
    }

    @Override
    public void onPause() {
        super.onPause();
        mMain.removeCallbacks(mSearch);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void styleChips() {
        for (int i = 0; i < mChips.size(); i++) {
            boolean on = i == mType;
            TextView c = mChips.get(i);
            c.setBackgroundResource(on ? R.drawable.duotone_chip_on : R.drawable.duotone_chip_off);
            c.setTextColor(on ? 0xFF0A0A0A : 0xFFF5F5F5);
        }
    }

    private void resolveProfile() {
        mMcVersion = null;
        mLoader = null;
        mGameDir = null;
        String id = "";
        try {
            MinecraftProfile p = LauncherProfiles.getCurrentProfile();
            mGameDir = Tools.getGameDirPath(p);
            id = p.lastVersionId == null ? "" : p.lastVersionId;
        } catch (Exception e) {
            // no profile selected yet
        }
        Matcher m = Pattern.compile("(?<![\\d.])1\\.\\d{1,2}(?:\\.\\d{1,2})?(?![\\d.])").matcher(id);
        if (m.find()) mMcVersion = m.group();
        String low = id.toLowerCase(Locale.ROOT);
        if (low.contains("neoforge")) mLoader = "neoforge";
        else if (low.contains("forge")) mLoader = "forge";
        else if (low.contains("fabric")) mLoader = "fabric";
        else if (low.contains("quilt")) mLoader = "quilt";
        String t = "Installing into: " + (id.isEmpty() ? "no profile selected" : id);
        if (mMcVersion != null) t += "  (Minecraft " + mMcVersion + (mLoader != null ? ", " + mLoader : "") + ")";
        mTarget.setText(t);
    }

    // ------------------------------------------------------------------ search

    private void search() {
        final String q = mQuery.getText().toString().trim();
        final int type = mType;
        final int seq = ++mSeq;
        final String mc = mMcVersion;
        final String loader = mLoader;
        PojavApplication.sExecutorService.execute(() -> {
            try {
                JSONArray facets = new JSONArray();
                facets.put(new JSONArray().put("project_type:" + TYPES[type]));
                if (mc != null) facets.put(new JSONArray().put("versions:" + mc));
                if (type == 0 && loader != null) facets.put(new JSONArray().put("categories:" + loader));
                String url = API + "search?limit=25&index=" + (q.isEmpty() ? "downloads" : "relevance")
                        + "&query=" + enc(q) + "&facets=" + enc(facets.toString());
                JSONArray hits = new JSONObject(httpGet(url)).getJSONArray("hits");
                final List<Hit> out = new ArrayList<>();
                for (int i = 0; i < hits.length(); i++) {
                    JSONObject o = hits.getJSONObject(i);
                    Hit h = new Hit();
                    h.id = o.getString("project_id");
                    h.title = o.optString("title");
                    h.desc = o.optString("description");
                    h.downloads = o.optLong("downloads");
                    out.add(h);
                }
                mMain.post(() -> {
                    if (!isAdded() || seq != mSeq) return;
                    mHits.clear();
                    mHits.addAll(out);
                    mAdapter.notifyDataSetChanged();
                    mEmpty.setVisibility(out.isEmpty() ? View.VISIBLE : View.GONE);
                    mEmpty.setText("Nothing found for this profile.");
                });
            } catch (Exception e) {
                mMain.post(() -> {
                    if (!isAdded() || seq != mSeq) return;
                    mHits.clear();
                    mAdapter.notifyDataSetChanged();
                    mEmpty.setVisibility(View.VISIBLE);
                    mEmpty.setText("Could not load results. Check your connection.");
                });
            }
        });
    }

    // ----------------------------------------------------------------- install

    private void install(final Hit h) {
        if (mGameDir == null) {
            toast("Select a profile first");
            return;
        }
        final int type = mType;
        final File dir = new File(mGameDir, FOLDERS[type]);
        h.state = 1;
        mAdapter.notifyDataSetChanged();
        PojavApplication.sExecutorService.execute(() -> {
            final List<String> names = new ArrayList<>();
            String error = null;
            try {
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
                installProject(h.id, type, dir, 0, new HashSet<String>(), names);
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String err = error;
            mMain.post(() -> {
                h.state = err == null ? 2 : 0;
                if (isAdded()) {
                    mAdapter.notifyDataSetChanged();
                    toast(err == null ? "Installed: " + join(names) : "Install failed: " + err);
                }
            });
        });
    }

    private void installProject(String projectId, int type, File dir, int depth,
                                Set<String> done, List<String> names) throws Exception {
        if (!done.add(projectId)) return;
        StringBuilder url = new StringBuilder(API + "project/" + projectId + "/version");
        String sep = "?";
        if (mMcVersion != null) {
            url.append(sep).append("game_versions=").append(enc(new JSONArray().put(mMcVersion).toString()));
            sep = "&";
        }
        if (type == 0 && mLoader != null) {
            url.append(sep).append("loaders=").append(enc(new JSONArray().put(mLoader).toString()));
        }
        JSONArray versions = new JSONArray(httpGet(url.toString()));
        if (versions.length() == 0) {
            throw new IOException("No compatible version for " + (mMcVersion == null ? "this profile" : mMcVersion));
        }
        JSONObject v = versions.getJSONObject(0);
        JSONArray files = v.getJSONArray("files");
        JSONObject f = files.getJSONObject(0);
        for (int i = 0; i < files.length(); i++) {
            if (files.getJSONObject(i).optBoolean("primary")) f = files.getJSONObject(i);
        }
        String name = new File(f.getString("filename")).getName();
        File out = new File(dir, name);
        if (!out.exists()) {
            String sha1 = f.has("hashes") ? f.getJSONObject("hashes").optString("sha1") : "";
            download(f.getString("url"), out, sha1);
        }
        names.add(name);
        if (type == 0 && depth == 0) {
            JSONArray deps = v.optJSONArray("dependencies");
            for (int i = 0; deps != null && i < deps.length(); i++) {
                JSONObject d = deps.getJSONObject(i);
                if ("required".equals(d.optString("dependency_type")) && !d.isNull("project_id")) {
                    try {
                        installProject(d.getString("project_id"), type, dir, 1, done, names);
                    } catch (Exception e) {
                        names.add("(a required mod could not be installed)");
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------- http

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static String httpGet(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", UA);
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        try (InputStream in = new BufferedInputStream(c.getInputStream())) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static void download(String url, File out, String sha1) throws Exception {
        File part = new File(out.getPath() + ".part");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", UA);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        try (InputStream in = new BufferedInputStream(c.getInputStream());
             FileOutputStream os = new FileOutputStream(part)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) {
                os.write(buf, 0, n);
                md.update(buf, 0, n);
            }
        } finally {
            c.disconnect();
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest()) hex.append(String.format(Locale.US, "%02x", b));
        if (!sha1.isEmpty() && !sha1.equalsIgnoreCase(hex.toString())) {
            part.delete();
            throw new IOException("Download was corrupted (checksum mismatch)");
        }
        if (!part.renameTo(out)) throw new IOException("Could not save " + out.getName());
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) sb.append(i == 0 ? "" : ", ").append(l.get(i));
        return sb.toString();
    }

    private void toast(String s) {
        if (isAdded()) Toast.makeText(requireContext(), s, Toast.LENGTH_LONG).show();
    }

    // ----------------------------------------------------------------- adapter

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {
        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_content, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            final Hit hit = mHits.get(position);
            h.title.setText(hit.title);
            h.desc.setText(hit.desc);
            h.meta.setText(String.format(Locale.US, "%,d downloads", hit.downloads));
            h.install.setText(hit.state == 1 ? "Installing..." : hit.state == 2 ? "Installed" : "Install");
            h.install.setEnabled(hit.state == 0);
            h.install.setOnClickListener(v -> install(hit));
        }

        @Override
        public int getItemCount() { return mHits.size(); }

        final class Holder extends RecyclerView.ViewHolder {
            final TextView title;
            final TextView desc;
            final TextView meta;
            final Button install;

            Holder(View v) {
                super(v);
                title = v.findViewById(R.id.item_content_title);
                desc = v.findViewById(R.id.item_content_desc);
                meta = v.findViewById(R.id.item_content_meta);
                install = v.findViewById(R.id.item_content_install);
            }
        }
    }
}
