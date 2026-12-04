package com.example.logviewer.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegistryStoreTest {

    @TempDir
    Path tmp;

    private static RegistryStore.StoredEntry entry(String id, String path) {
        RegistryStore.StoredEntry e = new RegistryStore.StoredEntry();
        e.id = id;
        e.type = "file";
        e.path = path;
        e.name = "한글 이름";
        return e;
    }

    @Test
    void persistsAndReloads() throws IOException {
        Path f = tmp.resolve("sub/registry.json");
        RegistryStore s = new RegistryStore(f);
        s.add(entry("ui-1", "/a/b.log"));
        s.add(entry("ui-2", "/a/c.log"));
        assertTrue(Files.isRegularFile(f));
        assertFalse(Files.exists(tmp.resolve("sub/registry.json.tmp")), "temp file must be moved away");

        RegistryStore reloaded = new RegistryStore(f);
        assertEquals(2, reloaded.list().size());
        assertEquals("한글 이름", reloaded.list().get(0).name);

        assertTrue(reloaded.remove("ui-1"));
        assertFalse(reloaded.remove("ui-1"));
        assertEquals(1, new RegistryStore(f).list().size());
    }

    @Test
    void corruptFileIsKeptAndStoreStartsEmpty() throws IOException {
        Path f = tmp.resolve("registry.json");
        Files.write(f, "{ not json".getBytes(StandardCharsets.UTF_8));
        RegistryStore s = new RegistryStore(f);
        assertEquals(0, s.list().size());
        assertTrue(Files.exists(tmp.resolve("registry.json.corrupt")), "corrupt file must be preserved");
        s.add(entry("ui-1", "/x.log"));
        assertEquals(1, new RegistryStore(f).list().size());
    }

    @Test
    void memoryOnlyStoreNeverTouchesDisk() throws IOException {
        RegistryStore s = new RegistryStore(null);
        s.add(entry("ui-1", "/x.log"));
        assertEquals(1, s.size());
        assertTrue(s.remove("ui-1"));
    }

    @Test
    void failedWriteRollsBackMemoryState() throws IOException {
        // the registry "file" is a directory -> the atomic move must fail
        Path f = Files.createDirectories(tmp.resolve("registry.json"));
        Files.write(f.resolve("keep.txt"), new byte[]{1});
        RegistryStore s = new RegistryStore(f);
        try {
            s.add(entry("ui-1", "/x.log"));
            org.junit.jupiter.api.Assertions.fail("expected IOException");
        } catch (IOException | RuntimeException expected) {
            // ok
        }
        assertEquals(0, s.size());
    }
}
