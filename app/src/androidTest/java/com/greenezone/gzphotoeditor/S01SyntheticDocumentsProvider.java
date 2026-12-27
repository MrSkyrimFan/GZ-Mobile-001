package com.greenezone.gzphotoeditor;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Check-only SAF root hosted by the standalone test package. */
public final class S01SyntheticDocumentsProvider extends DocumentsProvider {
    static final String APP_PACKAGE = "com.greenezone.gzphotoeditor.phonetest.v29";
    static final String TEST_PACKAGE = APP_PACKAGE + ".test";
    static final String AUTHORITY = TEST_PACKAGE + ".s01.synthetic";
    static final String ROOT_ID = "s01-synthetic-root";
    static final String ROOT_TITLE = "GZ S01 synthetic original";
    static final String ID = "s01-synthetic-tiff";
    static final String NAME = "GZ-S01-owned-original.tiff";
    static final String MIME = "image/tiff";
    static final String REVOKE = "gz.s01.revokeSyntheticReadOnce";
    static final String READ_AUDIT = "gz.s01.readSyntheticOpenAudit";
    static final int BYTES = 922;
    static final String SHA256 = "8ca6506a23cd73d9d87d5d74ff730b2bf6bfa5288a79e2c6d31b614688d84e5e";

    private static final Uri URI = DocumentsContract.buildDocumentUri(AUTHORITY, ID);
    private static final String[] ROOT_COLUMNS = {
        Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
        Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES, Root.COLUMN_ICON
    };
    private static final String[] DOCUMENT_COLUMNS = {
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE
    };

    private final AtomicBoolean revokeStarted = new AtomicBoolean();
    private final List<TargetOpen> appOpens = new ArrayList<>();
    private File fixture;
    private int targetUid = -1;

    @Override
    public boolean onCreate() {
        Context owner = attachedContext();
        if (!TEST_PACKAGE.equals(owner.getPackageName())) {
            throw new IllegalStateException("Unexpected S01 provider package");
        }
        try {
            targetUid = owner.getPackageManager().getPackageUid(APP_PACKAGE, 0);
            fixture = new File(owner.getFilesDir(), NAME);
            byte[] bytes = Base64.decode(TIFF16, Base64.DEFAULT);
            requireExactOriginal(bytes);
            if (!fixture.exists()) {
                Files.write(fixture.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            }
            if (!fixture.isFile() || fixture.length() != bytes.length
                    || !Arrays.equals(Files.readAllBytes(fixture.toPath()), bytes)) {
                throw new IllegalStateException("S01 fixture file differs from the registered original");
            }
            return true;
        } catch (PackageManager.NameNotFoundException | IOException failure) {
            throw new IllegalStateException("Could not initialize the S01 fixture", failure);
        }
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        Map<String, Object> fields = new HashMap<>();
        fields.put(Root.COLUMN_ROOT_ID, ROOT_ID);
        fields.put(Root.COLUMN_DOCUMENT_ID, ROOT_ID);
        fields.put(Root.COLUMN_TITLE, ROOT_TITLE);
        fields.put(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY);
        fields.put(Root.COLUMN_MIME_TYPES, MIME);
        fields.put(Root.COLUMN_ICON, android.R.drawable.ic_menu_gallery);
        return row(projection == null ? ROOT_COLUMNS.clone() : projection, fields);
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        return document(documentId, projection);
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        if (!ROOT_ID.equals(parentDocumentId)) {
            throw new FileNotFoundException();
        }
        return document(ID, projection);
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (signal != null) {
            signal.throwIfCanceled();
        }
        if (!ID.equals(documentId) || !"r".equals(mode)) {
            throw new FileNotFoundException();
        }
        int caller;
        try {
            caller = Binder.getCallingUidOrThrow();
        } catch (IllegalStateException ignored) {
            // The provider's own resolver can resolve its local transport in-process.
            caller = Process.myUid();
            if (Binder.getCallingUid() != caller) {
                throw new IllegalStateException("Unexpected S01 local resolver UID");
            }
        }
        long startedAt = SystemClock.elapsedRealtimeNanos();
        ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(fixture, ParcelFileDescriptor.MODE_READ_ONLY);
        long issuedAt = SystemClock.elapsedRealtimeNanos();
        if (caller == targetUid) {
            synchronized (appOpens) {
                appOpens.add(new TargetOpen(startedAt, issuedAt));
            }
        }
        return descriptor;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!REVOKE.equals(method) && !READ_AUDIT.equals(method)) {
            return super.call(method, arg, extras);
        }

        // ContentProvider.call does not enforce the document's read permission for this method.
        Context owner = attachedContext();
        int caller = Binder.getCallingUidOrThrow();
        int providerUid = Process.myUid();
        if (!ID.equals(arg) || extras != null || caller != targetUid || caller == providerUid
                || !APP_PACKAGE.equals(getCallingPackage())
                || !UserHandle.getUserHandleForUid(caller).equals(Process.myUserHandle())
                || owner.checkUriPermission(URI, Binder.getCallingPid(), caller,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("S01 control requires the registered app and this document's read grant");
        }
        Bundle receipt = openReceipt(owner, caller, providerUid);
        if (READ_AUDIT.equals(method)) {
            return receipt;
        }
        if (!revokeStarted.compareAndSet(false, true)) {
            throw new IllegalStateException("S01 revoke is single use");
        }

        long identity = Binder.clearCallingIdentity();
        try {
            revokeDocumentPermission(ID);
            byte[] bytes = readOwnDocument(owner);
            receipt.putString("digest", requireExactOriginal(bytes));
            receipt.putInt("length", bytes.length);
            return receipt;
        } catch (IOException failure) {
            throw new IllegalStateException("Could not reread the revoked S01 original", failure);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private Context attachedContext() {
        Context owner = getContext();
        if (owner == null) {
            throw new IllegalArgumentException("S01 provider has no attached context");
        }
        return owner;
    }

    private Bundle openReceipt(Context owner, int caller, int providerUid) {
        long[] started;
        long[] issued;
        synchronized (appOpens) {
            started = new long[appOpens.size()];
            issued = new long[started.length];
            for (int index = 0; index < started.length; index++) {
                TargetOpen open = appOpens.get(index);
                started[index] = open.startedAt;
                issued[index] = open.issuedAt;
            }
        }
        Bundle receipt = new Bundle();
        receipt.putString("uri", URI.toString());
        receipt.putInt("providerUid", providerUid);
        receipt.putInt("callerUid", caller);
        receipt.putString("providerPackage", owner.getPackageName());
        receipt.putLongArray("appOpenStarted", started);
        receipt.putLongArray("appOpenIssued", issued);
        return receipt;
    }

    private static byte[] readOwnDocument(Context owner) throws IOException {
        try (InputStream input = owner.getContentResolver().openInputStream(URI)) {
            if (input == null) {
                throw new IllegalArgumentException("S01 provider could not reopen its original");
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static String requireExactOriginal(byte[] bytes) {
        if (bytes.length != BYTES) {
            throw new IllegalStateException("S01 original has the wrong length");
        }
        byte[] hash;
        try {
            hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte digit : hash) {
            hex.append(Character.forDigit((digit & 0xff) >>> 4, 16));
            hex.append(Character.forDigit(digit & 0x0f, 16));
        }
        String digest = hex.toString();
        if (!SHA256.equals(digest)) {
            throw new IllegalStateException("S01 original has the wrong digest");
        }
        return digest;
    }

    private static Cursor document(String id, String[] projection) throws FileNotFoundException {
        Map<String, Object> fields = new HashMap<>();
        fields.put(Document.COLUMN_DOCUMENT_ID, id);
        fields.put(Document.COLUMN_FLAGS, 0);
        if (ROOT_ID.equals(id)) {
            fields.put(Document.COLUMN_DISPLAY_NAME, ROOT_TITLE);
            fields.put(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR);
        } else if (ID.equals(id)) {
            fields.put(Document.COLUMN_DISPLAY_NAME, NAME);
            fields.put(Document.COLUMN_MIME_TYPE, MIME);
            fields.put(Document.COLUMN_SIZE, (long) BYTES);
        } else {
            throw new FileNotFoundException();
        }
        return row(projection == null ? DOCUMENT_COLUMNS.clone() : projection, fields);
    }

    private static Cursor row(String[] columns, Map<String, Object> fields) {
        Object[] values = new Object[columns.length];
        for (int index = 0; index < columns.length; index++) {
            values[index] = fields.get(columns[index]);
        }
        MatrixCursor cursor = new MatrixCursor(columns);
        cursor.addRow(values);
        return cursor;
    }

    private static final class TargetOpen {
        final long startedAt;
        final long issuedAt;

        TargetOpen(long startedAt, long issuedAt) {
            if (startedAt > issuedAt) {
                throw new IllegalArgumentException("S01 descriptor clock moved backwards");
            }
            this.startedAt = startedAt;
            this.issuedAt = issuedAt;
        }
    }

    // 5 by 4 uncompressed TIFF16, embedded sRGB profile, constant RGB16 (24000, 18000, 9000).
    private static final String TIFF16 =
        "SUkqAAgAAAAQAAABBAABAAAABQAAAAEBBAABAAAABAAAAAIBAwADAAAAzgAAAAMBAwABAAAAAQAAAAYBAwABAAAAAgAAABEB"
        + "BAABAAAAIgMAABIBAwABAAAAAQAAABUBAwABAAAAAwAAABYBBAABAAAABAAAABcBBAABAAAAeAAAABoBBQABAAAA2gAAABsB"
        + "BQABAAAA2gAAABwBAwABAAAAAQAAACgBAwABAAAAAgAAAFMBAwADAAAA1AAAAHOHBwBAAgAA4gAAAAAAAAAQABAAEAABAAEA"
        + "AQBIAAAAAQAAAAAAAkAAAAAABDAAAG1udHJSR0IgWFlaIAfqAAsAHAAAAAAAAGFjc3AAAAAAAAAAAQAAAAAAAAAAAAAAAAAA"
        + "AAAAAAABAAD21gABAAAAANMtAAAAAKPN34V6811VwLDvvyr7FgYAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACmRl"
        + "c2MAAAD8AAAAQGNwcnQAAAE8AAAAaHd0cHQAAAGkAAAAFGNoYWQAAAG4AAAALHJYWVoAAAHkAAAAFGdYWVoAAAH4AAAAFGJY"
        + "WVoAAAIMAAAAFHJUUkMAAAIgAAAAIGdUUkMAAAIgAAAAIGJUUkMAAAIgAAAAIG1sdWMAAAAAAAAAAQAAAAxlblVTAAAAJAAA"
        + "ABwARwBaACAARQBkAGkAdABvAHIAIABQAHIAbwAgAHMAUgBHAEJtbHVjAAAAAAAAAAEAAAAMZW5VUwAAAEwAAAAcAEMAbwBw"
        + "AHkAcgBpAGcAaAB0ACAAMgAwADIANgAgAEcAcgBlAGUAbgBlAHoAbwBuAGUAIABTAG8AZgB0AHcAYQByAGUAIABMAEwAQ1hZ"
        + "WiAAAAAAAAD21gABAAAAANMtc2YzMgAAAAAAAQxCAAAF3v//8yUAAAeTAAD9kP//+6H///2iAAAD3AAAwG5YWVogAAAAAAAA"
        + "b6AAADj1AAADkFhZWiAAAAAAAABilwAAt4cAABjZWFlaIAAAAAAAACSfAAAPhAAAtsRwYXJhAAAAAAADAAAAAmZmAADypwAA"
        + "DVkAABPQAAAKW8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8B"
        + "dUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoI8BdUEYoIw==";
}
