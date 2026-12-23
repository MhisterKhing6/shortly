package shortly.mandmcorp.dev.shortly.config;

import java.time.Duration;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.CompoundIndexDefinition;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexDefinition;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Creates the indexes the newer features rely on (unique keys that stop double-recording, TTLs,
 * and indexes for heavy driver-payment queries). Index auto-creation is off in this app, so they
 * are created explicitly here. A failure is logged, never fatal, so startup can't be blocked by
 * old data.
 */
@Component
@Slf4j
public class IndexInitializer implements ApplicationRunner {

    private final MongoTemplate mongoTemplate;

    public IndexInitializer(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        // Counter cash-up
        ensure("counter_collections", new Index().on("parcelId", Sort.Direction.ASC).unique().named("parcel_unique"));
        ensure("counter_collections", compound("office_day_idx", "companyId", "officeId", "businessDate", "pickedUpAt"));
        ensure("counter_cashups", compound("office_date_unique", "officeId", "date").unique());
        // Driver payments
        ensure("driverAssignment", compound("driver_state_idx", "driverId", "state"));
        ensure("driverAssignment", compound("office_state_idx", "officeId", "state"));
        ensure("driverAssignment", new Index().on("payoutId", Sort.Direction.ASC).named("payout_idx"));
        ensure("driverAssignment", new Index().on("parcelId", Sort.Direction.ASC).named("parcel_idx"));
        ensure("driverAssignment", new Index().on("tripId", Sort.Direction.ASC).named("trip_idx"));
        ensure("driver_trips", compound("driver_arrived_idx", "driverId", "arrivedAt"));
        ensure("driver_payouts", compound("office_paid_idx", "officeId", "paidAt"));
        ensure("driver_payouts", compound("driver_paid_idx", "driverId", "paidAt"));
        ensure("driver_adjustments", compound("driver_open_idx", "driverId", "open"));
        ensure("drivers", compound("company_phone_idx", "companyId", "phoneNumbers"));
        // Assignments: one active assignment per parcel
        ensure("parcelss", new Index().on("activeAssignmentId", Sort.Direction.ASC).sparse().named("active_assignment_idx"));
        // Idempotency keys and customer access expire on their own
        ensure("idempotency_keys", new Index().on("createdAt", Sort.Direction.ASC).expire(Duration.ofHours(24)).named("ttl_24h"));
        ensure("customer_access", new Index().on("tokenHash", Sort.Direction.ASC).named("token_idx"));
        ensure("customer_access", new Index().on("expiresAt", Sort.Direction.ASC).expire(Duration.ZERO).named("ttl_expires"));
        ensure("customer_access", compound("phone_kind_idx", "phoneNumber", "kind", "createdAt"));
        // Delivery pricing, quotes, requests, vendor
        ensure("delivery_pricing_tables", compound("office_version_unique", "officeId", "version").unique());
        ensure("delivery_quotes", new Index().on("expiresAt", Sort.Direction.ASC).expire(Duration.ofDays(30)).named("ttl_30d"));
        ensure("distance_cache", new Index().on("key", Sort.Direction.ASC).unique().named("key_unique"));
        ensure("customer_delivery_requests", new Index().on("paystackReference", Sort.Direction.ASC).unique().sparse().named("reference_unique"));
        ensure("vendor_applications", compound("phone_created_idx", "phoneNumber", "createdAt"));
        // Fleet (SOP Vol. 7)
        ensure("fleet_vehicles", compound("company_asset_unique", "companyId", "assetId").unique());
        ensure("fleet_vehicles", compound("company_plate_unique", "companyId", "plateNumber").unique().sparse());
        ensure("fleet_vehicles", compound("company_office_status_idx", "companyId", "officeId", "status"));
        ensure("fleet_vehicles", new Index().on("defaultRiderId", Sort.Direction.ASC).sparse().named("default_rider_idx"));
        ensure("fleet_vehicle_events", compound("vehicle_at_idx", "vehicleId", "at"));
        ensure("fleet_documents", compound("owner_type_idx", "ownerId", "docType", "replacedById"));
        ensure("fleet_documents", compound("company_expiry_idx", "companyId", "expiresOn"));
        // One open check-out per vehicle and per rider, even under concurrent requests.
        ensure("fleet_checkouts", new Index().on("vehicleId", Sort.Direction.ASC).unique()
                .partial(PartialIndexFilter.of(Criteria.where("status").is("OUT"))).named("vehicle_open_unique"));
        ensure("fleet_checkouts", new Index().on("riderId", Sort.Direction.ASC).unique()
                .partial(PartialIndexFilter.of(Criteria.where("status").is("OUT"))).named("rider_open_unique"));
        ensure("fleet_checkouts", compound("company_office_date_idx", "companyId", "officeId", "date"));
        ensure("fleet_inspections", compound("rider_date_idx", "riderId", "date", "at"));
        ensure("fleet_inspections", compound("company_office_date_idx", "companyId", "officeId", "date"));
        ensure("fleet_defects", compound("vehicle_status_idx", "vehicleId", "status"));
        ensure("fleet_defects", compound("company_office_status_idx", "companyId", "officeId", "status"));
        ensure("fleet_work_orders", compound("vehicle_status_idx", "vehicleId", "status"));
        ensure("fleet_incidents", compound("company_office_at_idx", "companyId", "officeId", "at"));
        ensure("fleet_incidents", compound("rider_at_idx", "riderId", "at"));
        ensure("fleet_fuel", compound("vehicle_at_idx", "vehicleId", "at"));
        ensure("fleet_fuel", new Index().on("fuelRequestId", Sort.Direction.ASC).unique().sparse().named("fuel_request_unique"));
        ensure("fleet_transfers", compound("company_status_idx", "companyId", "status"));
        ensure("fleet_observations", compound("rider_at_idx", "riderId", "at"));
        // Rider app: phone GPS points (id = riderId_at, so resends are duplicates) kept 90 days; push devices
        ensure("rider_locations", compound("rider_at_idx", "riderId", "at"));
        ensure("rider_locations", new Index().on("atDate", Sort.Direction.ASC).expire(Duration.ofDays(90)).named("ttl_90d"));
        ensure("rider_devices", new Index().on("riderId", Sort.Direction.ASC).named("rider_idx"));
        // People & HR (SOP Vol. 9)
        ensure("people_employees", new Index().on("userId", Sort.Direction.ASC).unique().sparse().named("user_unique"));
        ensure("people_employees", compound("company_office_status_idx", "companyId", "officeId", "status"));
        ensure("people_employees", compound("company_phone_idx", "companyId", "phoneNumber"));
        ensure("people_attendance", compound("employee_date_unique", "employeeId", "date").unique());
        ensure("people_attendance", compound("company_office_date_idx", "companyId", "officeId", "date"));
        ensure("people_attendance_reports", compound("employee_date_unique", "employeeId", "date").unique());
        ensure("people_training", compound("employee_competency_unique", "employeeId", "competency").unique());
        ensure("people_probations", new Index().on("employeeId", Sort.Direction.ASC).unique().named("employee_unique"));
        ensure("people_leave", compound("employee_from_idx", "employeeId", "from"));
        ensure("people_leave", compound("company_office_status_idx", "companyId", "officeId", "status"));
        ensure("people_reviews", compound("employee_period_unique", "employeeId", "period").unique());
        ensure("people_reviews", compound("company_office_period_idx", "companyId", "officeId", "period"));
        ensure("people_kpi_plans", compound("employee_period_unique", "employeeId", "period").unique());
        ensure("people_cases", compound("company_office_status_idx", "companyId", "officeId", "status"));
        ensure("people_cases", compound("employee_kind_idx", "employeeId", "kind"));
        ensure("people_timeline", compound("employee_at_idx", "employeeId", "at"));
        ensure("people_documents", compound("employee_type_idx", "employeeId", "type"));
        ensure("people_movements", compound("employee_status_idx", "employeeId", "status"));
        ensure("people_exits", compound("employee_status_idx", "employeeId", "status"));
        ensure("people_pay_adjustments", compound("employee_month_idx", "employeeId", "month"));
        // Storage Hub: every query is scoped by company; refs and tokens are unique.
        ensure("storage_facilities", compound("company_code_unique", "companyId", "code").unique());
        ensure("storage_locations", compound("facility_code_unique", "facilityId", "code").unique());
        ensure("storage_locations", new Index().on("qrToken", Sort.Direction.ASC).unique().sparse().named("qr_unique"));
        ensure("storage_customers", compound("company_phone_idx", "companyId", "phone"));
        ensure("storage_bookings", compound("company_key_unique", "companyId", "idempotencyKey").unique().sparse());
        ensure("storage_bookings", compound("company_ref_unique", "companyId", "ref").unique());
        ensure("storage_bookings", new Index().on("receiptToken", Sort.Direction.ASC).unique().named("receipt_unique"));
        ensure("storage_bookings", compound("company_facility_status_idx", "companyId", "facilityId", "status", "createdAt"));
        ensure("storage_bookings", compound("customer_idx", "companyId", "customerId"));
        ensure("storage_items", compound("company_ref_unique", "companyId", "ref").unique());
        ensure("storage_items", new Index().on("qrToken", Sort.Direction.ASC).unique().named("qr_unique"));
        ensure("storage_items", new Index().on("bookingId", Sort.Direction.ASC).named("booking_idx"));
        ensure("storage_items", compound("facility_status_idx", "facilityId", "status"));
        ensure("storage_items", compound("location_status_idx", "locationId", "status"));
        ensure("storage_events", compound("item_at_idx", "itemId", "at"));
        ensure("storage_events", compound("company_facility_at_idx", "companyId", "facilityId", "at"));
        ensure("storage_events", new Index().on("bookingId", Sort.Direction.ASC).named("booking_idx"));
        ensure("storage_payments", new Index().on("bookingId", Sort.Direction.ASC).named("booking_idx"));
        ensure("storage_authorisations", new Index().on("bookingId", Sort.Direction.ASC).named("booking_idx"));
        ensure("storage_receipts", new Index().on("bookingId", Sort.Direction.ASC).named("booking_idx"));
        ensure("storage_incidents", compound("company_facility_status_idx", "companyId", "facilityId", "status"));
        ensure("storage_incidents", compound("company_ref_unique", "companyId", "ref").unique());
        ensure("storage_overrides", compound("company_facility_status_idx", "companyId", "facilityId", "status"));
        ensure("storage_counts", compound("facility_status_idx", "facilityId", "status"));
        ensure("storage_staff", compound("company_user_unique", "companyId", "userId").unique());
        ensure("storage_audit", compound("company_at_idx", "companyId", "at"));
        ensure("storage_photos", compound("company_item_idx", "companyId", "itemId"));
        ensure("storage_job_runs", new Index().on("at", Sort.Direction.ASC).expire(Duration.ofDays(30)).named("ttl_30d"));

        // Contact centre (CONTACT_CENTRE_BACKEND_SPEC / TELEPHONY_SPEC)
        ensure("cc_tasks", compound("company_status_office_idx", "companyId", "status", "officeId"));
        ensure("cc_tasks", compound("company_source_idx", "companyId", "sourceKey"));
        ensure("cc_tasks", compound("parcel_kind_status_idx", "parcelId", "kind", "status"));
        ensure("cc_tasks", new Index().on("ticketId", Sort.Direction.ASC).sparse().named("ticket_idx"));
        ensure("cc_tasks", compound("company_phone_idx", "companyId", "phone"));
        ensure("cc_tasks", compound("claimed_idx", "claimedById", "status"));
        ensure("cc_interactions", compound("company_started_idx", "companyId", "startedAt"));
        ensure("cc_interactions", compound("agent_started_idx", "agentId", "startedAt"));
        ensure("cc_interactions", new Index().on("taskId", Sort.Direction.ASC).sparse().named("task_idx"));
        ensure("cc_interactions", new Index().on("ticketId", Sort.Direction.ASC).sparse().named("ticket_idx"));
        ensure("cc_interactions", compound("company_phone_idx", "companyId", "phone"));
        ensure("cc_interactions", new Index().on("callId", Sort.Direction.ASC).sparse().named("call_idx"));
        ensure("cc_tickets", compound("company_ref_unique", "companyId", "ref").unique());
        ensure("cc_tickets", compound("company_status_idx", "companyId", "status", "resolveDueAt"));
        ensure("cc_tickets", compound("company_phone_idx", "companyId", "phone"));
        ensure("cc_qa_reviews", compound("company_agent_idx", "companyId", "agentId", "createdAt"));
        ensure("cc_qa_reviews", new Index().on("interactionId", Sort.Direction.ASC).named("interaction_idx"));
        ensure("cc_agents", compound("company_office_status_idx", "companyId", "officeId", "status"));
        ensure("cc_agent_status_log", compound("agent_at_idx", "agentId", "at"));
        ensure("cc_agent_status_log", compound("company_at_idx", "companyId", "at"));
        ensure("cc_access_log", compound("company_at_idx", "companyId", "at"));
        ensure("cc_templates", new Index().on("companyId", Sort.Direction.ASC).named("company_idx"));
        ensure("cc_articles", new Index().on("companyId", Sort.Direction.ASC).named("company_idx"));
        ensure("cc_calls", compound("company_created_idx", "companyId", "createdAt"));
        ensure("cc_calls", compound("company_status_idx", "companyId", "status"));
        ensure("cc_calls", compound("agent_created_idx", "agentId", "createdAt"));
        ensure("cc_calls", new Index().on("providerCallId", Sort.Direction.ASC).sparse().named("provider_call_idx"));
        ensure("cc_calls", new Index().on("providerLegIds", Sort.Direction.ASC).named("provider_leg_idx"));
        ensure("cc_calls", compound("company_phone_idx", "companyId", "customerPhone"));
        ensure("cc_phone_lines", new Index().on("number", Sort.Direction.ASC).unique().named("number_unique"));
        ensure("cc_phone_lines", compound("company_office_idx", "companyId", "officeId"));
        ensure("cc_provider_events", new Index().on("receivedAt", Sort.Direction.ASC).expire(Duration.ofDays(30)).named("ttl_30d"));
        // Returns to the sender: one open return per parcel
        ensure("parcel_returns", new Index().on("openParcelId", Sort.Direction.ASC).unique().sparse().named("open_parcel_unique"));
        ensure("parcel_returns", compound("company_from_idx", "companyId", "fromOfficeId", "startedAt"));
        ensure("parcel_returns", compound("company_to_idx", "companyId", "toOfficeId", "startedAt"));
        ensure("parcelss", compound("returns_candidates_idx", "companyId", "officeId", "isDelivered", "returnCount"));
    }

    private static Index compound(String name, String... fields) {
        org.bson.Document keys = new org.bson.Document();
        for (String f : fields) keys.append(f, 1);
        return new CompoundIndexDefinition(keys).named(name);
    }

    private void ensure(String collection, IndexDefinition index) {
        try {
            mongoTemplate.indexOps(collection).createIndex(index);
        } catch (RuntimeException e) {
            log.warn("Could not create index {} on {}: {}", index.getIndexOptions().get("name"), collection, e.getMessage());
        }
    }
}
