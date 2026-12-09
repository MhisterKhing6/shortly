package shortly.mandmcorp.dev.shortly.service.fleet;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import shortly.mandmcorp.dev.shortly.dto.request.FleetRequests;
import shortly.mandmcorp.dev.shortly.enums.DeliveryStatus;
import shortly.mandmcorp.dev.shortly.enums.UserStatusEnum;
import shortly.mandmcorp.dev.shortly.model.DeliveryAssignments;
import shortly.mandmcorp.dev.shortly.model.ParcelInfo;
import shortly.mandmcorp.dev.shortly.model.User;
import shortly.mandmcorp.dev.shortly.model.fleet.Defect;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectCategory;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectSource;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.EventKind;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.IncidentStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.IncidentType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Severity;
import shortly.mandmcorp.dev.shortly.model.fleet.Incident;
import shortly.mandmcorp.dev.shortly.model.fleet.Vehicle;
import shortly.mandmcorp.dev.shortly.service.rider.RiderServiceInterface;

/** Part F: incidents, parcel handover to a rescue rider, review and close. */
@Service
@RequiredArgsConstructor
public class IncidentService {

    private final MongoTemplate mongo;
    private final FleetAccess access;
    private final FleetCore core;
    private final FleetEventService events;
    private final FleetRefService refs;
    private final DefectService defects;
    private final InspectionService inspections;
    private final FleetNotifier notifier;
    private final RiderServiceInterface riderService;
    private final shortly.mandmcorp.dev.shortly.service.people.PeopleGate peopleGate;

    public List<Incident> list(String status, String type, String officeId) {
        FleetAccess.Caller c = access.caller();
        Criteria cr = FleetAccess.companyCriteria(c);
        if (c.isRider()) {
            cr.orOperator(Criteria.where("riderId").is(c.id()), Criteria.where("reportedById").is(c.id()));
        } else {
            String office = access.officeFilter(c, officeId);
            if (office != null) cr.and("officeId").is(office);
        }
        if (!FleetAccess.blank(status)) cr.and("status").is(DefectService.parse(IncidentStatus.class, status, "status"));
        if (!FleetAccess.blank(type)) cr.and("type").is(DefectService.parse(IncidentType.class, type, "type"));
        List<Incident> list = mongo.find(new Query(cr).with(Sort.by(Sort.Direction.DESC, "at")).limit(500), Incident.class);
        list.forEach(this::fillLive);
        return list;
    }

    public Incident get(String id) {
        return fillLive(incident(access.caller(), id));
    }

    public Incident report(FleetRequests.IncidentBody b) {
        FleetAccess.Caller c = access.caller();
        if (b == null || b.getType() == null) throw FleetAccess.bad("type", "Choose what happened.");
        if (FleetAccess.blank(b.getDescription())) throw FleetAccess.bad("description", "Describe what happened.");
        User rider = null;
        Vehicle v = null;
        if (c.isRider()) {
            rider = c.user();
            v = !FleetAccess.blank(b.getVehicleId()) ? core.vehicle(c, b.getVehicleId()) : core.riderVehicle(c.id(), c.companyId());
        } else {
            if (!FleetAccess.blank(b.getRiderId())) rider = core.rider(c, b.getRiderId());
            if (!FleetAccess.blank(b.getVehicleId())) v = core.vehicle(c, b.getVehicleId());
            else if (rider != null) v = core.riderVehicle(rider.getUserId(), c.companyId());
        }
        String officeId = v != null ? v.getOfficeId() : rider != null ? FleetCore.riderOffice(rider) : c.officeId();
        long now = System.currentTimeMillis();
        Incident inc = mongo.insert(Incident.builder()
                .companyId(c.companyId())
                .ref(refs.next("IN", c.companyId()))
                .type(b.getType())
                .vehicleId(v == null ? null : v.getId())
                .assetId(v == null ? null : v.getAssetId())
                .riderId(rider == null ? null : rider.getUserId())
                .riderName(rider == null ? null : rider.getName())
                .officeId(officeId)
                .at(b.getAt() != null ? b.getAt() : now)
                .latitude(b.getLatitude())
                .longitude(b.getLongitude())
                .locationText(b.getLocationText())
                .description(b.getDescription().trim())
                .injuries(b.getInjuries())
                .emergencyCalled(b.getEmergencyCalled())
                .policeReported(b.getPoliceReported())
                .policeRef(b.getPoliceRef())
                .insuranceRef(b.getInsuranceRef())
                .thirdParties(b.getThirdParties())
                .witnesses(b.getWitnesses())
                .photos(b.getPhotos())
                .cashOnHand(b.getCashOnHand())
                .status(IncidentStatus.OPEN)
                .reportedById(c.id())
                .reportedByName(c.name())
                .notes(new ArrayList<>())
                .build());
        if (v != null) {
            events.add(v, EventKind.INCIDENT, inc.getRef() + " " + FleetRules.label(b.getType()) + ": " + inc.getDescription(), c.id(), c.name());
            if (b.getType() == IncidentType.BREAKDOWN || b.getType() == IncidentType.ACCIDENT || b.getType() == IncidentType.THEFT) {
                core.takeOffRoad(v, FleetRules.label(b.getType()) + " (" + inc.getRef() + ")", c.id(), c.name());
                if (b.getType() != IncidentType.THEFT) {
                    Defect d = defects.create(v, DefectSource.INCIDENT,
                            b.getType() == IncidentType.ACCIDENT ? DefectCategory.BODY : DefectCategory.OTHER, Severity.HIGH,
                            inc.getRef() + " " + FleetRules.label(b.getType()) + ": " + inc.getDescription(), b.getPhotos(), null,
                            c.id(), c.name(), rider == null ? null : rider.getUserId(), rider == null ? null : rider.getName());
                    inc.setDefectId(d.getId());
                    mongo.save(inc);
                }
            }
        }
        StringBuilder sms = new StringBuilder("Incident ").append(inc.getRef()).append(": ").append(FleetRules.label(b.getType()).toUpperCase());
        if (rider != null) sms.append(", rider ").append(rider.getName()).append(" (").append(rider.getPhoneNumber()).append(")");
        if (v != null) sms.append(", vehicle ").append(v.getAssetId());
        if (b.getLatitude() != null && b.getLongitude() != null) {
            sms.append(". Location: https://maps.google.com/?q=").append(b.getLatitude()).append(',').append(b.getLongitude());
        } else if (!FleetAccess.blank(b.getLocationText())) {
            sms.append(". Location: ").append(b.getLocationText());
        }
        sms.append(". ").append(inc.getDescription());
        notifier.smsManagers(officeId, sms.toString());
        return fillLive(inc);
    }

    public Incident handover(String id, FleetRequests.HandoverBody b) {
        FleetAccess.Caller c = access.staff();
        Incident inc = incident(c, id);
        if (inc.getStatus() != IncidentStatus.OPEN) throw FleetAccess.conflict("Incident " + inc.getRef() + " is " + FleetRules.label(inc.getStatus()) + ".");
        if (inc.getRiderId() == null) throw FleetAccess.conflict("This incident has no rider, so there are no parcels to hand over.");
        if (b == null || FleetAccess.blank(b.getToRiderId())) throw FleetAccess.bad("toRiderId", "Choose the rescue rider.");
        if (b.getToRiderId().equals(inc.getRiderId())) throw FleetAccess.bad("toRiderId", "Choose a different rider.");
        if (b.getAssignmentIds() == null || b.getAssignmentIds().isEmpty()) throw FleetAccess.bad("assignmentIds", "Choose the parcels to hand over.");
        if (b.getCashAmount() != null && b.getCashAmount() < 0) throw FleetAccess.bad("cashAmount", "Enter 0 or more.");
        User rescue = core.rider(c, b.getToRiderId());
        if (rescue.getStatus() != UserStatusEnum.ACTIVE || rescue.getOfficeIds() == null || !rescue.getOfficeIds().contains(inc.getOfficeId())) {
            throw FleetAccess.bad("toRiderId", rescue.getName() + " isn't an active rider of this station.");
        }
        List<Incident.ParcelOnBoard> onBoard = liveParcels(inc.getRiderId());
        Set<String> onBoardAssignments = new LinkedHashSet<>();
        onBoard.forEach(p -> onBoardAssignments.add(p.getAssignmentId()));
        for (String aid : b.getAssignmentIds()) {
            if (!onBoardAssignments.contains(aid)) throw FleetAccess.bad("assignmentIds", "Assignment " + aid + " isn't on this rider.");
        }
        // The rescue rider must be available, trained and fit to ride (the original rider isn't checked).
        peopleGate.check(rescue, null, c.name());
        inspections.assignmentGate(rescue);
        List<String> moved = riderService.handoverParcels(b.getAssignmentIds(), inc.getRiderId(), rescue,
                "Incident " + inc.getRef() + ": handed over to " + rescue.getName());
        inc.setParcelsOnBoard(onBoard.stream().filter(p -> b.getAssignmentIds().contains(p.getAssignmentId())).toList());
        inc.setHandover(Incident.Handover.builder()
                .toRiderId(rescue.getUserId())
                .toRiderName(rescue.getName())
                .parcelIds(moved)
                .cashAmount(b.getCashAmount() == null ? 0.0 : b.getCashAmount())
                .at(System.currentTimeMillis())
                .byName(c.name())
                .note(b.getNote())
                .ledgerApplied(false)
                .build());
        inc.setStatus(IncidentStatus.HANDOVER_DONE);
        mongo.save(inc);
        Vehicle v = core.vehicleById(inc.getVehicleId());
        events.add(v, EventKind.INCIDENT, inc.getRef() + ": " + moved.size() + " parcel(s) and GHS "
                + DefectService.money(inc.getHandover().getCashAmount()) + " handed to " + rescue.getName(), c.id(), c.name());
        return inc;
    }

    public Incident update(String id, FleetRequests.IncidentUpdateBody b) {
        FleetAccess.Caller c = access.staff();
        Incident inc = incident(c, id);
        if (inc.getStatus() == IncidentStatus.CLOSED) throw FleetAccess.conflict("Incident " + inc.getRef() + " is closed.");
        if (b == null) return fillLive(inc);
        if (b.getStatus() != null && b.getStatus() != IncidentStatus.UNDER_REVIEW) {
            throw FleetAccess.bad("status", "Status can only be set to under review here; close the incident to finish it.");
        }
        if (b.getPoliceRef() != null) inc.setPoliceRef(b.getPoliceRef());
        if (b.getInsuranceRef() != null) inc.setInsuranceRef(b.getInsuranceRef());
        if (b.getStatus() != null) {
            if (inc.getStatus() == IncidentStatus.OPEN && !liveParcels(inc.getRiderId()).isEmpty()) {
                throw FleetAccess.conflict("Hand over or account for the rider's parcels first.");
            }
            inc.setStatus(IncidentStatus.UNDER_REVIEW);
        }
        if (!FleetAccess.blank(b.getNote())) {
            if (inc.getNotes() == null) inc.setNotes(new ArrayList<>());
            inc.getNotes().add(new Incident.Note(System.currentTimeMillis(), c.name(), b.getNote().trim()));
        }
        mongo.save(inc);
        return fillLive(inc);
    }

    public Incident close(String id, FleetRequests.IncidentCloseBody b) {
        FleetAccess.Caller c = access.staff();
        Incident inc = incident(c, id);
        if (inc.getStatus() == IncidentStatus.CLOSED) throw FleetAccess.conflict("Incident " + inc.getRef() + " is already closed.");
        if (b == null || FleetAccess.blank(b.getOutcome())) throw FleetAccess.bad("outcome", "Record the outcome.");
        if (inc.getStatus() == IncidentStatus.OPEN && inc.getRiderId() != null && !liveParcels(inc.getRiderId()).isEmpty()) {
            throw FleetAccess.conflict("Hand over or account for the rider's parcels first.");
        }
        if (inc.getStatus() == IncidentStatus.OPEN) inc.setParcelsOnBoard(List.of());
        inc.setOutcome(b.getOutcome().trim());
        inc.setLessons(b.getLessons());
        inc.setStatus(IncidentStatus.CLOSED);
        inc.setClosedAt(System.currentTimeMillis());
        inc.setClosedByName(c.name());
        mongo.save(inc);
        events.add(core.vehicleById(inc.getVehicleId()), EventKind.INCIDENT, inc.getRef() + " closed: " + inc.getOutcome(), c.id(), c.name());
        return inc;
    }

    // ---- helpers ----
    private Incident incident(FleetAccess.Caller c, String id) {
        Incident inc = id == null ? null : mongo.findById(id, Incident.class);
        if (inc == null || !Objects.equals(inc.getCompanyId(), c.companyId())) throw FleetAccess.notFound("Incident not found");
        if (c.isRider()) {
            if (!c.id().equals(inc.getRiderId()) && !c.id().equals(inc.getReportedById())) throw FleetAccess.notFound("Incident not found");
        } else if (!access.canSee(c, inc.getCompanyId(), inc.getOfficeId())) {
            throw FleetAccess.notFound("Incident not found");
        }
        return inc;
    }

    /** While OPEN, parcels on board are read live from the rider's active assignments. */
    private Incident fillLive(Incident inc) {
        if (inc.getStatus() == IncidentStatus.OPEN) {
            inc.setParcelsOnBoard(inc.getRiderId() == null ? List.of() : liveParcels(inc.getRiderId()));
        }
        return inc;
    }

    List<Incident.ParcelOnBoard> liveParcels(String riderId) {
        if (riderId == null) return List.of();
        List<DeliveryAssignments> active = mongo.find(new Query(Criteria.where("riderInfo.riderId").is(riderId)
                .and("status").in(DeliveryStatus.ASSIGNED, DeliveryStatus.ACCEPTED, DeliveryStatus.PICKED_UP)), DeliveryAssignments.class);
        List<Incident.ParcelOnBoard> out = new ArrayList<>();
        for (DeliveryAssignments a : active) {
            if (a.getParcels() == null) continue;
            for (ParcelInfo p : a.getParcels()) {
                if (p.isDelivered() || p.isReturned()) continue;
                out.add(new Incident.ParcelOnBoard(a.getAssignmentId(), p.getParcelId(), p.getReceiverName(), p.getParcelAmount()));
            }
        }
        return out;
    }
}
