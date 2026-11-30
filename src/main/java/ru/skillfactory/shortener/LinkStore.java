package ru.skillfactory.shortener;

import java.io.IOException;
import java.util.Collection;
import java.util.Map;

interface LinkStore {
    Map<String, ShortLink> load() throws IOException;
    void save(Collection<ShortLink> links) throws IOException;
}
