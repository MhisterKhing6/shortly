package shortly.mandmcorp.dev.shortly.service.modules;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import shortly.mandmcorp.dev.shortly.model.Company;
import shortly.mandmcorp.dev.shortly.repository.CompanyRepository;

/**
 * A company's products, read on every guarded request. Cached for 30 seconds so the guard doesn't add
 * a database read to each call; a change made through this server is applied at once with {@link #evict}.
 */
@Component
public class CompanyProductsCache {

    private static final long TTL_MS = 30_000;

    private record Entry(Optional<List<String>> products, long at) {}

    private final CompanyRepository companyRepository;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    public CompanyProductsCache(CompanyRepository companyRepository) {
        this.companyRepository = companyRepository;
    }

    /** The company's products; null when the company has none set (legacy) or there is no company. */
    public List<String> products(String companyId) {
        if (companyId == null) return null;
        long now = System.currentTimeMillis();
        Entry e = cache.get(companyId);
        if (e == null || now - e.at() > TTL_MS) {
            List<String> p = companyRepository.findById(companyId).map(Company::getProducts).orElse(null);
            e = new Entry(Optional.ofNullable(p == null ? null : List.copyOf(p)), now);
            cache.put(companyId, e);
        }
        return e.products().orElse(null);
    }

    public void evict(String companyId) {
        if (companyId != null) cache.remove(companyId);
    }
}
