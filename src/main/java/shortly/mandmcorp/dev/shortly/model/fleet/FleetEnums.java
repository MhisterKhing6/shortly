package shortly.mandmcorp.dev.shortly.model.fleet;

/** Enumerations for fleet records (SOP Volume 7). Values match the frontend's fleetRules.ts exactly. */
public final class FleetEnums {
    private FleetEnums() {}

    public enum InspectionPolicy { BLOCK, WARN }
    public enum VehicleType { MOTORCYCLE, TRICYCLE, VAN, CAR }
    public enum Ownership { OWNED, FINANCED, LEASED }
    public enum VehicleStatus { ACTIVE, RESTRICTED, IN_REPAIR, OUT_OF_SERVICE, IN_TRANSIT, PENDING_DISPOSAL, DISPOSED }
    public enum OwnerType { VEHICLE, RIDER }
    public enum DocType { INSURANCE, ROADWORTHY, REGISTRATION, DRIVING_LICENCE, OTHER }
    public enum FuelLevel { EMPTY, QUARTER, HALF, THREE_QUARTER, FULL }
    public enum TransferStatus { IN_TRANSIT, RECEIVED, REJECTED, CANCELLED }
    public enum DisposalReason { UNSAFE, UNECONOMIC_REPAIR, OBSOLETE, ACCIDENT_WRITE_OFF, SALE, OTHER }
    public enum DisposalMethod { SALE, WRITE_OFF, SCRAP, RETURN_TO_LESSOR }
    public enum DisposalStatus { PENDING_APPROVAL, APPROVED, REJECTED }
    public enum ItemResult { OK, MONITOR, FAIL, NA }
    public enum Disposition { PASS, PASS_WITH_MONITORING, DO_NOT_DISPATCH }
    public enum InspectionStatus { SUBMITTED, VERIFIED, REJECTED }
    public enum CheckoutStatus { OUT, RETURNED }
    public enum DefectSource { INSPECTION, RIDER_REPORT, MANAGER, INCIDENT, CHECK_IN }
    public enum DefectCategory { BRAKES, TYRES, STEERING, ELECTRICAL, ENGINE, CHAIN, SUSPENSION, STRUCTURE, BODY, DELIVERY_BOX, TRACKER, OTHER }
    public enum Severity { LOW, MEDIUM, HIGH, CRITICAL }
    public enum DefectDisposition { CONTINUE_MONITOR, RESTRICTED, REMOVE_FROM_SERVICE }
    public enum DefectStatus { OPEN, IN_REPAIR, FIXED, CLOSED }
    public enum WorkOrderKind { PREVENTIVE, REPAIR, ACCIDENT }
    public enum WorkOrderStatus { REQUESTED, AWAITING_APPROVAL, APPROVED, REJECTED, AT_WORKSHOP, DONE, VERIFIED, CANCELLED }
    public enum IncidentType { BREAKDOWN, ACCIDENT, THEFT, NEAR_MISS, OTHER }
    public enum IncidentStatus { OPEN, HANDOVER_DONE, UNDER_REVIEW, CLOSED }
    public enum ObservationAction { COACHED, WARNING, DISCIPLINE, NOT_DISPATCHED }
    public enum EventKind { STATUS, CHECKOUT, INSPECTION, DEFECT, WORK_ORDER, TRANSFER, FUEL, INCIDENT, DOCUMENT, DISPOSAL }
}
