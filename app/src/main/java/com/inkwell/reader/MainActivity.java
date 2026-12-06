package com.inkwell.reader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Collections;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

public class MainActivity extends Activity {
    private static final int REQUEST_OPEN_EPUB = 4101;
    private static final int REQUEST_SAVE_AS = 4102;
    private static final String PREFS = "lumen_reader";
    private static final String PREF_URI = "last_book_uri";
    private static final String LOCAL_HOST = "reader.local";
    private static final long MAX_UNPACKED_BYTES = 400L * 1024L * 1024L;
    private static final int MAX_ZIP_ENTRIES = 30000;

    private WebView webView;
    private SharedPreferences preferences;
    private Uri currentBookUri;
    private File bookRoot;
    private File sourceArchive;
    private File originalDir;
    private File workingDir;
    private File pendingSaveAsArchive;
    private String bookTitle = "";
    private String sourceFileName = "book.epub";
    private String opfPath = "";
    private final List<String> entryOrder = new ArrayList<>();
    private final Map<String, Long> entryTimes = new HashMap<>();
    private final List<Chapter> chapters = new ArrayList<>();
    private final List<String> editableFiles = new ArrayList<>();
    private final Set<String> modifiedPaths = Collections.synchronizedSet(new HashSet<>());
    private volatile boolean editorOpen = false;
    private boolean pageReady = false;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.rgb(23, 25, 29));
        getWindow().setNavigationBarColor(Color.rgb(17, 19, 23));
        getWindow().getDecorView().setSystemUiVisibility(0);
        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.rgb(23, 25, 29));
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setDefaultTextEncodingName("UTF-8");
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setMediaPlaybackRequiresUserGesture(true);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.addJavascriptInterface(new ReaderBridge(), "Native");
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new ReaderWebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pageReady = true;
                runJs("window.appStart && window.appStart()");
            }
        });
        setContentView(webView);
        webView.loadUrl("https://" + LOCAL_HOST + "/app/index.html");
    }

    @Override
    protected void onStart() {
        super.onStart();
        String lastUri = preferences.getString(PREF_URI, null);
        if (lastUri != null && currentBookUri == null) {
            try {
                Uri uri = Uri.parse(lastUri);
                loadBookFromUriAsync(uri, false);
            } catch (Exception ignored) {
                preferences.edit().remove(PREF_URI).apply();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            if (requestCode == REQUEST_SAVE_AS) {
                runJs("window.onSaveResult && window.onSaveResult(false, 'Save As cancelled')");
            }
            return;
        }

        Uri uri = data.getData();
        if (requestCode == REQUEST_OPEN_EPUB) {
            try {
                int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                try { getContentResolver().takePersistableUriPermission(uri, flags); } catch (Exception ignored) { }
                loadBookFromUriAsync(uri, true);
            } catch (Exception e) {
                showToast("Could not open this EPUB: " + safeMessage(e));
                runJs("window.onBookError && window.onBookError(" + jsString(safeMessage(e)) + ")");
            }
        } else if (requestCode == REQUEST_SAVE_AS) {
            final File archive = pendingSaveAsArchive;
            pendingSaveAsArchive = null;
            ioExecutor.execute(() -> {
                try {
                    writeArchiveToUri(archive, uri);
                    try (InputStream in = new BufferedInputStream(new FileInputStream(archive));
                         OutputStream out = new BufferedOutputStream(new FileOutputStream(sourceArchive))) { copy(in, out); }
                    try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); } catch (Exception ignored) { }
                    currentBookUri = uri;
                    preferences.edit().putString(PREF_URI, uri.toString()).apply();
                    commitWorkingCopyAsBaseline();
                    runOnUiThread(() -> runJs("window.onSaveResult && window.onSaveResult(true, 'Saved a new EPUB copy')"));
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        runJs("window.onSaveResult && window.onSaveResult(false, " + jsString(safeMessage(e)) + ")");
                        showToast("Save As failed: " + safeMessage(e));
                    });
                }
            });
        }
    }

    @Override
    public void onBackPressed() {
        if (editorOpen) {
            runJs("window.handleAndroidBack && window.handleAndroidBack()");
        } else if (pageReady && webView != null) {
            webView.evaluateJavascript("window.handleAndroidBack ? window.handleAndroidBack() : true", value -> {
                if ("true".equals(value)) showExitDialog();
            });
        } else {
            showExitDialog();
        }
    }

    private void showExitDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Close Lumen Reader?")
                .setMessage(isBookDirty() ? "You have unsaved EPUB changes. Close without saving?" : "Close the reader?")
                .setNegativeButton("Stay", (d, w) -> d.dismiss())
                .setPositiveButton("Close", (d, w) -> finish())
                .show();
    }

    private void runJs(String javascript) {
        if (webView != null && pageReady) webView.post(() -> webView.evaluateJavascript(javascript, null));
    }

    private void showToast(String message) {
        runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
    }

    private void chooseBook() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/epub+zip", "application/zip", "application/octet-stream"});
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_OPEN_EPUB);
    }


    private void loadBookFromUriAsync(Uri uri, boolean announce) {
        runJs("window.showBookLoading && window.showBookLoading()");
        ioExecutor.execute(() -> {
            try {
                loadBookFromUri(uri, announce);
                runOnUiThread(() -> {
                    runJs("window.onNativeBookReady && window.onNativeBookReady(" + bookInfoJson().toString() + ")");
                    if (announce) showToast("Opened " + bookTitle);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    runJs("window.onBookError && window.onBookError(" + jsString(safeMessage(e)) + ")");
                    showToast("Could not open this EPUB: " + safeMessage(e));
                });
            }
        });
    }

    private void loadBookFromUri(Uri uri, boolean announce) throws Exception {
        File previousRoot = bookRoot;
        File previousSource = sourceArchive;
        File previousOriginal = originalDir;
        File previousWorking = workingDir;
        Uri previousUri = currentBookUri;
        String previousTitle = bookTitle;
        String previousFileName = sourceFileName;
        String previousOpf = opfPath;
        List<String> previousOrder = new ArrayList<>(entryOrder);
        Map<String, Long> previousTimes = new HashMap<>(entryTimes);
        List<Chapter> previousChapters = new ArrayList<>(chapters);
        List<String> previousEditable = new ArrayList<>(editableFiles);
        Set<String> previousModified = new HashSet<>(modifiedPaths);

        File library = new File(getFilesDir(), "library");
        if (!library.exists() && !library.mkdirs()) throw new IOException("Cannot create the library folder");
        File base = new File(library, "book-" + System.nanoTime());
        if (!base.mkdirs()) throw new IOException("Cannot create the book workspace");
        try {
            bookRoot = base;
            sourceFileName = queryDisplayName(uri);
            if (sourceFileName == null || sourceFileName.trim().isEmpty()) sourceFileName = "book.epub";
            sourceArchive = new File(base, "original.epub");
            originalDir = new File(base, "original");
            workingDir = new File(base, "working");
            try (InputStream raw = getContentResolver().openInputStream(uri)) {
                if (raw == null) throw new IOException("The selected file could not be opened");
                try (InputStream in = new BufferedInputStream(raw);
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(sourceArchive))) {
                    copy(in, out);
                }
            }
            extractArchive(sourceArchive, originalDir);
            copyDirectory(originalDir, workingDir);
            parseEpub();
            modifiedPaths.clear();
            currentBookUri = uri;
            preferences.edit().putString(PREF_URI, uri.toString()).apply();
            if (previousRoot != null && !previousRoot.equals(base)) deleteRecursively(previousRoot);
        } catch (Exception error) {
            deleteRecursively(base);
            bookRoot = previousRoot;
            sourceArchive = previousSource;
            originalDir = previousOriginal;
            workingDir = previousWorking;
            currentBookUri = previousUri;
            bookTitle = previousTitle;
            sourceFileName = previousFileName;
            opfPath = previousOpf;
            entryOrder.clear(); entryOrder.addAll(previousOrder);
            entryTimes.clear(); entryTimes.putAll(previousTimes);
            chapters.clear(); chapters.addAll(previousChapters);
            editableFiles.clear(); editableFiles.addAll(previousEditable);
            modifiedPaths.clear(); modifiedPaths.addAll(previousModified);
            throw error;
        }
    }

    private void extractArchive(File archive, File destination) throws Exception {
        deleteRecursively(destination);
        if (!destination.mkdirs() && !destination.isDirectory()) throw new IOException("Cannot create EPUB workspace");
        entryOrder.clear();
        entryTimes.clear();
        long total = 0;
        try (ZipFile zip = new ZipFile(archive)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int count = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (++count > MAX_ZIP_ENTRIES) throw new IOException("This EPUB contains too many ZIP entries");
                String name = normalizeArchivePath(entry.getName());
                if (name.isEmpty()) continue;
                String orderedName = name + (entry.isDirectory() && !name.endsWith("/") ? "/" : "");
                if (!entryOrder.contains(orderedName)) entryOrder.add(orderedName);
                entryTimes.put(name, entry.getTime());
                File target = safeChild(destination, name);
                if (entry.isDirectory()) {
                    if (!target.mkdirs() && !target.isDirectory()) throw new IOException("Cannot create EPUB directory");
                } else {
                    File parent = target.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("Cannot create EPUB folder");
                    try (InputStream in = new BufferedInputStream(zip.getInputStream(entry));
                         OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
                        byte[] buffer = new byte[16384];
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            total += read;
                            if (total > MAX_UNPACKED_BYTES) throw new IOException("This EPUB expands beyond the 400 MB safety limit");
                            out.write(buffer, 0, read);
                        }
                    }
                }
            }
        }
        File mime = new File(destination, "mimetype");
        if (!mime.isFile()) throw new IOException("This ZIP is not a valid EPUB (missing mimetype file)");
        String mimeText = readText(mime).trim();
        if (!"application/epub+zip".equals(mimeText)) throw new IOException("This file is not a valid EPUB package");
    }

    private void parseEpub() throws Exception {
        chapters.clear();
        editableFiles.clear();
        File container = new File(originalDir, "META-INF/container.xml");
        if (!container.isFile()) throw new IOException("EPUB container.xml was not found");
        Document containerDoc = parseXml(container);
        Element rootfile = firstElement(containerDoc, "rootfile");
        if (rootfile == null) throw new IOException("EPUB package document was not found");
        opfPath = decodeHrefPath(rootfile.getAttribute("full-path"));
        File opf = safeChild(originalDir, opfPath);
        if (!opf.isFile()) throw new IOException("The EPUB package document is missing");
        Document opfDoc = parseXml(opf);

        bookTitle = textOfFirst(opfDoc, "title");
        if (bookTitle.isEmpty()) bookTitle = stripExtension(sourceFileName);
        String opfFolder = "";
        int slash = opfPath.lastIndexOf('/');
        if (slash >= 0) opfFolder = opfPath.substring(0, slash + 1);

        Map<String, ManifestItem> manifest = new LinkedHashMap<>();
        NodeList items = elements(opfDoc, "item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            String id = item.getAttribute("id");
            String href = item.getAttribute("href");
            String media = item.getAttribute("media-type");
            if (!id.isEmpty() && !href.isEmpty()) {
                String resolved = resolveArchivePath(opfFolder, href);
                manifest.put(id, new ManifestItem(resolved, media));
            }
        }

        NodeList refs = elements(opfDoc, "itemref");
        for (int i = 0; i < refs.getLength(); i++) {
            Element ref = (Element) refs.item(i);
            ManifestItem item = manifest.get(ref.getAttribute("idref"));
            if (item == null) continue;
            if (!isXhtmlPath(item.path, item.mediaType)) continue;
            File file = safeChild(originalDir, item.path);
            if (!file.isFile()) continue;
            String label = chapterHeading(file);
            if (label.isEmpty()) label = new File(item.path).getName().replaceAll("(?i)\\.(xhtml|html?)$", "").replace('_', ' ');
            chapters.add(new Chapter(item.path, label));
        }
        for (String item : entryOrder) {
            String path = item.endsWith("/") ? item.substring(0, item.length() - 1) : item;
            if (isEditablePath(path)) editableFiles.add(path);
        }
        if (chapters.isEmpty()) throw new IOException("No readable XHTML chapters were found in this EPUB");
    }

    private JSONObject bookInfoJson() {
        JSONObject result = new JSONObject();
        try {
            result.put("title", bookTitle);
            result.put("chapterCount", chapters.size());
            JSONArray chapterArray = new JSONArray();
            for (Chapter chapter : chapters) {
                JSONObject c = new JSONObject();
                c.put("href", chapter.path);
                c.put("title", chapter.title);
                chapterArray.put(c);
            }
            result.put("chapters", chapterArray);
            JSONArray filesArray = new JSONArray();
            for (String path : editableFiles) filesArray.put(path);
            result.put("editableFiles", filesArray);
            result.put("dirty", isBookDirty());
        } catch (Exception ignored) { }
        return result;
    }

    private String chapterHeading(File file) {
        try {
            String prefix;
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                byte[] buffer = new byte[32768];
                int count = in.read(buffer);
                prefix = count <= 0 ? "" : new String(buffer, 0, count, StandardCharsets.UTF_8);
            }
            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                    "<(?:[A-Za-z0-9_-]+:)?(?:h1|h2|title|h3)\\b[^>]*>(.*?)</(?:[A-Za-z0-9_-]+:)?(?:h1|h2|title|h3)\\s*>",
                    java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL);
            java.util.regex.Matcher matcher = pattern.matcher(prefix);
            if (!matcher.find()) return "";
            String title = matcher.group(1).replaceAll("(?s)<[^>]+>", " ").replaceAll("\\s+", " ").trim();
            title = title.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'");
            return title.length() > 100 ? title.substring(0, 97) + "…" : title;
        } catch (Exception ignored) { return ""; }
    }

    private Document parseXml(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        // Android's built-in DocumentBuilderFactory throws UnsupportedOperationException
        // from setXIncludeAware(), even when passed false. XInclude is not needed for EPUB
        // container/OPF parsing, so leave this unsupported setter out. External entities and
        // DTD loading are disabled explicitly below.
        factory.setExpandEntityReferences(false);
        try { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true); } catch (Exception ignored) { }
        try { factory.setFeature("http://xml.org/sax/features/external-general-entities", false); } catch (Exception ignored) { }
        try { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false); } catch (Exception ignored) { }
        try { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false); } catch (Exception ignored) { }
        try { factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", ""); } catch (Exception ignored) { }
        try { factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", ""); } catch (Exception ignored) { }
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(file);
    }

    private NodeList elements(Document doc, String localName) {
        NodeList list = doc.getElementsByTagNameNS("*", localName);
        if (list.getLength() == 0) list = doc.getElementsByTagName(localName);
        return list;
    }

    private Element firstElement(Document doc, String localName) {
        NodeList list = elements(doc, localName);
        return list.getLength() == 0 ? null : (Element) list.item(0);
    }

    private String textOfFirst(Document doc, String localName) {
        NodeList list = elements(doc, localName);
        if (list.getLength() == 0) return "";
        return list.item(0).getTextContent().replaceAll("\\s+", " ").trim();
    }

    private boolean isXhtmlPath(String path, String media) {
        String lower = path.toLowerCase(Locale.ROOT);
        return (media != null && media.toLowerCase(Locale.ROOT).contains("xhtml")) ||
                lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm");
    }

    private boolean isEditablePath(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm") ||
                lower.endsWith(".css") || lower.endsWith(".xml") || lower.endsWith(".opf") ||
                lower.endsWith(".ncx") || lower.endsWith(".svg") || lower.endsWith(".js") ||
                lower.endsWith(".json") || lower.endsWith(".txt") || lower.endsWith(".md");
    }

    private String getChapterText(String path) throws Exception {
        File file = safeChild(workingDir, normalizeArchivePath(path));
        if (!file.isFile()) throw new IOException("XHTML file not found in this EPUB");
        if (file.length() > 12L * 1024L * 1024L) throw new IOException("This XHTML file is too large to edit in the in-app editor");
        return readText(file);
    }

    private synchronized void stageChapter(String path, String content) throws Exception {
        String safePath = normalizeArchivePath(path);
        if (!isEditablePath(safePath)) throw new IOException("This file type is not supported by the source editor");
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 12L * 1024L * 1024L) throw new IOException("The edited document is larger than 12 MB");
        File target = safeChild(workingDir, safePath);
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("Cannot create document folder");
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) { out.write(bytes); }
        File original = safeChild(originalDir, safePath);
        if (!original.isFile() || !Arrays.equals(bytes, readBytes(original))) modifiedPaths.add(safePath);
        else modifiedPaths.remove(safePath);
    }

    private boolean isBookDirty() {
        return !modifiedPaths.isEmpty();
    }

    private File buildArchive() throws Exception {
        if (workingDir == null || sourceArchive == null) throw new IOException("Open an EPUB first");
        File output = new File(bookRoot, "edited-build.epub");
        if (output.exists() && !output.delete()) throw new IOException("Cannot prepare a new EPUB file");
        List<String> ordered = new ArrayList<>();
        if (entryOrder.contains("mimetype")) ordered.add("mimetype");
        for (String name : entryOrder) {
            if (name.equals("mimetype") || name.endsWith("/")) continue;
            if (!ordered.contains(name)) ordered.add(name);
        }
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(output)))) {
            zip.setLevel(java.util.zip.Deflater.DEFAULT_COMPRESSION);
            for (String name : ordered) {
                File input = safeChild(workingDir, name);
                if (!input.isFile()) continue;
                ZipEntry entry = new ZipEntry(name);
                Long time = entryTimes.get(name);
                if (time != null && time > 0) entry.setTime(time);
                if ("mimetype".equals(name)) {
                    byte[] bytes = readBytes(input);
                    CRC32 crc = new CRC32();
                    crc.update(bytes);
                    entry.setMethod(ZipEntry.STORED);
                    entry.setSize(bytes.length);
                    entry.setCompressedSize(bytes.length);
                    entry.setCrc(crc.getValue());
                    zip.putNextEntry(entry);
                    zip.write(bytes);
                } else {
                    zip.putNextEntry(entry);
                    try (InputStream in = new BufferedInputStream(new FileInputStream(input))) { copy(in, zip); }
                }
                zip.closeEntry();
            }
        }
        return output;
    }

    private void saveOverwrite(String href, String content) throws Exception {
        if (href != null && !href.isEmpty()) stageChapter(href, content == null ? "" : content);
        if (!isBookDirty()) throw new IOException("There are no EPUB changes to save");
        if (currentBookUri == null) throw new IOException("The original file location is no longer available; use Save As");
        File archive = buildArchive();
        try {
            writeArchiveToUri(archive, currentBookUri);
        } catch (Exception writeError) {
            // Keep a local copy of the last saved EPUB and try to restore it if a provider fails mid-write.
            try { writeArchiveToUri(sourceArchive, currentBookUri); } catch (Exception restoreError) {
                writeError.addSuppressed(restoreError);
            }
            throw writeError;
        }
        try (InputStream in = new BufferedInputStream(new FileInputStream(archive));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(sourceArchive))) { copy(in, out); }
        commitWorkingCopyAsBaseline();
    }

    private void startSaveAs(String href, String content) throws Exception {
        if (href != null && !href.isEmpty()) stageChapter(href, content == null ? "" : content);
        if (!isBookDirty()) throw new IOException("There are no EPUB changes to save");
        pendingSaveAsArchive = buildArchive();
        runOnUiThread(() -> {
            String base = bookTitle == null ? "Book" : bookTitle;
            base = base.replaceAll("(?i)\\.epub$", "").replaceAll("[\\\\/:*?\"<>|]", "_").trim();
            if (base.isEmpty()) base = "Book";
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/epub+zip");
            intent.putExtra(Intent.EXTRA_TITLE, base + " - edited.epub");
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(intent, REQUEST_SAVE_AS);
        });
    }

    private void writeArchiveToUri(File archive, Uri uri) throws Exception {
        ContentResolver resolver = getContentResolver();
        OutputStream out;
        try {
            out = resolver.openOutputStream(uri, "wt");
        } catch (Exception first) {
            out = resolver.openOutputStream(uri, "w");
        }
        if (out == null) throw new IOException("Android could not open the destination file for writing");
        try (InputStream in = new BufferedInputStream(new FileInputStream(archive)); OutputStream target = new BufferedOutputStream(out)) {
            copy(in, target);
            target.flush();
        }
    }

    private synchronized void commitWorkingCopyAsBaseline() throws Exception {
        // Only changed XHTML/HTML documents need a new baseline.
        List<String> changed;
        synchronized (modifiedPaths) { changed = new ArrayList<>(modifiedPaths); }
        for (String path : changed) {
            File source = safeChild(workingDir, path);
            File target = safeChild(originalDir, path);
            if (source.isFile()) {
                File parent = target.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("Cannot update the saved baseline");
                try (InputStream in = new BufferedInputStream(new FileInputStream(source));
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
                    copy(in, out);
                }
            }
        }
        modifiedPaths.removeAll(changed);
    }


    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        } catch (Exception ignored) { }
        return null;
    }

    private WebResourceResponse notFound() {
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", new HashMap<>(), new java.io.ByteArrayInputStream(new byte[0]));
    }

    private class ReaderWebViewClient extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            return intercept(request.getUrl());
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
            return intercept(Uri.parse(url));
        }

        private WebResourceResponse intercept(Uri uri) {
            if (uri == null || !LOCAL_HOST.equals(uri.getHost())) return notFound();
            String path = uri.getPath() == null ? "/" : uri.getPath();
            String encodedPath = uri.getEncodedPath() == null ? path : uri.getEncodedPath();
            try {
                if (path.startsWith("/app/")) {
                    String assetPath = path.substring(1);
                    InputStream in = getAssets().open(assetPath);
                    return new WebResourceResponse(mimeType(assetPath), textMime(assetPath) ? "UTF-8" : null, in);
                }
                if (path.startsWith("/book/")) {
                    if (workingDir == null) return notFound();
                    String relative = Uri.decode(encodedPath.substring("/book/".length()));
                    File file = safeChild(workingDir, normalizeArchivePath(relative));
                    if (!file.isFile()) return notFound();
                    return new WebResourceResponse(mimeType(file.getName()), textMime(file.getName()) ? "UTF-8" : null,
                            new BufferedInputStream(new FileInputStream(file)));
                }
            } catch (Exception ignored) { }
            return notFound();
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            return uri == null || !LOCAL_HOST.equals(uri.getHost());
        }
    }

    private String mimeType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".xhtml")) return "application/xhtml+xml";
        if (lower.endsWith(".opf")) return "application/oebps-package+xml";
        if (lower.endsWith(".ncx")) return "application/x-dtbncx+xml";
        if (lower.endsWith(".xml")) return "application/xml";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".js")) return "application/javascript";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".woff")) return "font/woff";
        if (lower.endsWith(".woff2")) return "font/woff2";
        if (lower.endsWith(".ttf")) return "font/ttf";
        if (lower.endsWith(".otf")) return "font/otf";
        String ext = "";
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) ext = name.substring(dot + 1);
        String found = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.ROOT));
        return found == null ? "application/octet-stream" : found;
    }

    private boolean textMime(String name) {
        String m = mimeType(name);
        return m.startsWith("text/") || m.contains("xml") || m.contains("javascript");
    }

    private class ReaderBridge {
        @JavascriptInterface public void openBook() { runOnUiThread(() -> chooseBook()); }
        @JavascriptInterface public String getBookInfo() { return bookInfoJson().toString(); }
        @JavascriptInterface public boolean hasBook() { return workingDir != null && !chapters.isEmpty(); }
        @JavascriptInterface public String getBookTitle() { return bookTitle == null ? "" : bookTitle; }
        @JavascriptInterface public String getChapterText(String href) {
            try { return MainActivity.this.getChapterText(href); }
            catch (Exception e) { return "<!-- Unable to load this file: " + safeMessage(e).replace("--", "—") + " -->"; }
        }
        @JavascriptInterface public boolean stageChapter(String href, String content) {
            try { MainActivity.this.stageChapter(href, content); return true; }
            catch (Exception e) { showToast("Could not stage edit: " + safeMessage(e)); return false; }
        }
        @JavascriptInterface public boolean isBookDirty() { return MainActivity.this.isBookDirty(); }
        @JavascriptInterface public boolean saveOverwrite(String href, String content) {
            try { MainActivity.this.saveOverwrite(href, content); showToast("EPUB saved"); return true; }
            catch (Exception e) { showToast("Save failed: " + safeMessage(e)); return false; }
        }
        @JavascriptInterface public boolean saveAs(String href, String content) {
            try { MainActivity.this.startSaveAs(href, content); return true; }
            catch (Exception e) { showToast("Save As failed: " + safeMessage(e)); return false; }
        }
        @JavascriptInterface public void setEditorOpen(boolean open) { editorOpen = open; }
        @JavascriptInterface public void toast(String message) { showToast(message); }
    }

    private static class Chapter {
        final String path;
        final String title;
        Chapter(String path, String title) { this.path = path; this.title = title; }
    }

    private static class ManifestItem {
        final String path;
        final String mediaType;
        ManifestItem(String path, String mediaType) { this.path = path; this.mediaType = mediaType; }
    }

    private String normalizeArchivePath(String raw) throws IOException {
        if (raw == null) throw new IOException("Invalid EPUB path");
        String p = raw.replace('\\', '/');
        while (p.startsWith("/")) p = p.substring(1);
        List<String> parts = new ArrayList<>();
        for (String segment : p.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) continue;
            if (segment.equals("..")) {
                if (parts.isEmpty()) throw new IOException("Unsafe path in EPUB");
                parts.remove(parts.size() - 1);
            } else {
                if (segment.indexOf('\0') >= 0) throw new IOException("Invalid path in EPUB");
                parts.add(segment);
            }
        }
        StringBuilder joined = new StringBuilder();
        for (String part : parts) {
            if (joined.length() > 0) joined.append('/');
            joined.append(part);
        }
        return joined.toString();
    }

    private String decodeHrefPath(String href) throws IOException {
        String cleanHref = href == null ? "" : href.split("[?#]", 2)[0];
        try { cleanHref = URLDecoder.decode(cleanHref.replace("+", "%2B"), "UTF-8"); }
        catch (Exception e) { throw new IOException("Invalid encoded path in EPUB", e); }
        return normalizeArchivePath(cleanHref);
    }

    private String resolveArchivePath(String baseFolder, String href) throws IOException {
        String cleanHref = href == null ? "" : href.split("[?#]", 2)[0];
        try { cleanHref = URLDecoder.decode(cleanHref.replace("+", "%2B"), "UTF-8"); }
        catch (Exception e) { throw new IOException("Invalid encoded path in EPUB", e); }
        String combined = cleanHref.startsWith("/") ? cleanHref.substring(1) : (baseFolder == null ? "" : baseFolder) + cleanHref;
        return normalizeArchivePath(combined);
    }

    private File safeChild(File root, String relative) throws IOException {
        String safe = normalizeArchivePath(relative);
        File base = root.getCanonicalFile();
        File child = new File(base, safe).getCanonicalFile();
        String prefix = base.getPath() + File.separator;
        if (!child.equals(base) && !child.getPath().startsWith(prefix)) throw new IOException("Unsafe EPUB file path");
        return child;
    }

    private static String readText(File file) throws IOException {
        return new String(readBytes(file), StandardCharsets.UTF_8);
    }

    private static byte[] readBytes(File file) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file)); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            copy(in, out);
            return out.toByteArray();
        }
    }


    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[32768];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
    }

    private static void copyDirectory(File from, File to) throws IOException {
        if (!from.exists()) return;
        if (from.isDirectory()) {
            if (!to.exists() && !to.mkdirs()) throw new IOException("Cannot create workspace directory");
            File[] children = from.listFiles();
            if (children != null) for (File child : children) copyDirectory(child, new File(to, child.getName()));
        } else {
            File parent = to.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("Cannot create workspace directory");
            try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) { copy(in, out); }
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static String stripExtension(String value) { return value == null ? "Book" : value.replaceAll("(?i)\\.epub$", ""); }
    private static String safeMessage(Throwable error) {
        String m = error == null ? "Unknown error" : error.getMessage();
        return m == null || m.trim().isEmpty() ? "Unknown error" : m;
    }
    private static String jsString(String value) {
        if (value == null) return "''";
        return JSONObject.quote(value);
    }
}
