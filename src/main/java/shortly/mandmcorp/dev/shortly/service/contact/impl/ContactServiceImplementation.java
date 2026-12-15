package shortly.mandmcorp.dev.shortly.service.contact.impl;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import shortly.mandmcorp.dev.shortly.enums.ContactType;
import shortly.mandmcorp.dev.shortly.model.Contacts;
import shortly.mandmcorp.dev.shortly.repository.ContaceRepository;
import shortly.mandmcorp.dev.shortly.service.contact.ContactServiceInterface;

/**
 * Service implementation for contact management operations.
 * Handles contact search and filtering with pagination.
 * 
 * @author Shortly Team
 * @version 1.0
 * @since 1.0
 */
@Service
@Slf4j
@AllArgsConstructor
public class ContactServiceImplementation implements ContactServiceInterface {
    
    private final ContaceRepository contactRepository;
    private final org.springframework.data.mongodb.core.MongoTemplate mongoTemplate;
    
    /**
     * Searches contacts with various filters and pagination.
     * 
     * @param name contact name filter
     * @param phoneNumber phone number filter
     * @param email email filter
     * @param type contact type filter
     * @param vehicleNumber vehicle number filter
     * @param address address filter
     * @param pageable pagination parameters
     * @return Page of ContactResponse
     */
    @Override
    public Page<Contacts> searchContacts(String name, String phoneNumber, String email, 
                                       ContactType type, String vehicleNumber, String address, Pageable pageable) {
        log.info("Searching contacts with filters - name: {}, phone: {}, email: {}, type: {}, vehicle: {}, address: {}", 
                name, phoneNumber, email, type, vehicleNumber, address);
        
        // Only the caller's company's contacts (the endpoint sits under the public /api-user path,
        // so this also refuses anonymous callers with a 401).
        String company = shortly.mandmcorp.dev.shortly.utils.CurrentUser.get().getCompanyId();
        org.springframework.data.mongodb.core.query.Criteria cr =
            org.springframework.data.mongodb.core.query.Criteria.where("companyId").is(company);
        if(name != null && !name.isEmpty()) {
            cr.and("name").regex(java.util.regex.Pattern.quote(name), "i");
        } else if(phoneNumber != null && !phoneNumber.isEmpty()) {
            cr.and("phoneNumber").regex(java.util.regex.Pattern.quote(phoneNumber));
        } else if(email != null && !email.isEmpty()) {
            cr.and("email").regex(java.util.regex.Pattern.quote(email), "i");
        } else if(type != null) {
            cr.and("type").is(type);
        } else if(vehicleNumber != null && !vehicleNumber.isEmpty()) {
            cr.and("vehicleNumber").regex(java.util.regex.Pattern.quote(vehicleNumber), "i");
        } else if(address != null && !address.isEmpty()) {
            cr.and("address").regex(java.util.regex.Pattern.quote(address), "i");
        }
        org.springframework.data.mongodb.core.query.Query q = new org.springframework.data.mongodb.core.query.Query(cr);
        long total = mongoTemplate.count(q, Contacts.class);
        q.with(pageable);
        Page<Contacts> contacts = new org.springframework.data.domain.PageImpl<>(mongoTemplate.find(q, Contacts.class), pageable, total);
        return contacts;
    }
}