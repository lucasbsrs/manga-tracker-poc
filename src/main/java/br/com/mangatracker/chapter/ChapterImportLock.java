package br.com.mangatracker.chapter;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class ChapterImportLock {
    private final Set<Long> active = ConcurrentHashMap.newKeySet();

    public boolean acquire(long mangaId) {
        return active.add(mangaId);
    }

    public void release(long mangaId) {
        active.remove(mangaId);
    }
}
