package shortly.mandmcorp.dev.shortly.dto.request;

import java.util.List;

import lombok.Data;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectCategory;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DefectDisposition;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DisposalMethod;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DisposalReason;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.DocType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.FuelLevel;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.IncidentStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.IncidentType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.ObservationAction;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Ownership;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.OwnerType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.Severity;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleStatus;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.VehicleType;
import shortly.mandmcorp.dev.shortly.model.fleet.FleetEnums.WorkOrderKind;
import shortly.mandmcorp.dev.shortly.model.fleet.Inspection;
import shortly.mandmcorp.dev.shortly.model.fleet.WorkOrder;

/** Request bodies of the fleet endpoints (SOP Volume 7). Who/when fields always come from the token. */
public final class FleetRequests {
    private FleetRequests() {}

    @Data
    public static class VehicleBody {
        private String assetId;
        private VehicleType type;
        private String make;
        private String model;
        private Integer year;
        private String colour;
        private String plateNumber;
        private String chassisNumber;
        private String engineNumber;
        private Long acquiredOn;
        private Double purchasePrice;
        private Ownership ownership;
        private String financier;
        private String officeId;
        private String trackerId;
        private String trackerImei;
        private Double odometerKm;
        private Double lastServiceKm;
        private Long lastServiceAt;
        private Integer serviceIntervalKm;
        private Integer serviceIntervalDays;
        private Integer expectedLifeKm;
        private Integer expectedLifeMonths;
        /** Usual rider; "" clears it. */
        private String defaultRiderId;
        private List<String> photos;
        private String notes;
    }

    @Data
    public static class StatusBody {
        private VehicleStatus status;
        private String reason;
    }

    @Data
    public static class DocumentBody {
        private OwnerType ownerType;
        private String ownerId;
        private DocType docType;
        private String number;
        private Long issuedOn;
        private Long expiresOn;
        private String fileUrl;
        private String replacesId;
    }

    @Data
    public static class TransferBody {
        private String vehicleId;
        private String toOfficeId;
        private String reason;
        private String transporterName;
        private Double odometerKm;
        private FuelLevel fuelLevel;
        private String condition;
        private String accessories;
    }

    @Data
    public static class ReceiveBody {
        private Boolean accept;
        private Double odometerKm;
        private String note;
        private String discrepancy;
    }

    @Data
    public static class DisposalBody {
        private DisposalReason reason;
        private DisposalMethod method;
        private Double proceeds;
        private String buyer;
        private String notes;
        private boolean brandingRemoved;
        private boolean trackerRemoved;
        private boolean documentsRetained;
        private String evidenceUrl;
    }

    @Data
    public static class DecisionBody {
        private Boolean approve;
        private String note;
        private String reason;
    }

    @Data
    public static class InspectionBody {
        private String vehicleId;
        private Double odometerKm;
        private FuelLevel fuelLevel;
        private List<Inspection.Item> items;
        private Inspection.Readiness readiness;
        private String notes;
    }

    @Data
    public static class CheckoutBody {
        private String vehicleId;
        private String riderId;
        private String inspectionId;
        private Double odometerKm;
        private FuelLevel fuelLevel;
        private String condition;
        private boolean keysIssued;
        private List<String> equipment;
        private boolean afterHoursApproved;
        private String afterHoursReason;
        private String override;
    }

    @Data
    public static class DamageBody {
        private DefectCategory category;
        private Severity severity;
        private String description;
    }

    @Data
    public static class ReturnBody {
        private Double odometerKm;
        private FuelLevel fuelLevel;
        private String condition;
        private Boolean keysReturned;
        private DamageBody newDamage;
    }

    @Data
    public static class DefectBody {
        private String vehicleId;
        private DefectCategory category;
        private Severity severity;
        private String description;
        private List<String> photos;
    }

    @Data
    public static class DefectDispositionBody {
        private DefectDisposition disposition;
        private Severity severity;
        private String note;
    }

    @Data
    public static class NoteBody {
        private String note;
    }

    @Data
    public static class WorkOrderBody {
        private String vehicleId;
        private WorkOrderKind kind;
        private List<String> defectIds;
        private String description;
        private String vendorName;
        private String vendorPhone;
        private Double quoteAmount;
        private String quoteUrl;
        private Boolean emergency;
    }

    @Data
    public static class QuoteBody {
        private String vendorName;
        private String vendorPhone;
        private Double quoteAmount;
        private String quoteUrl;
    }

    @Data
    public static class OdometerBody {
        private Double odometerKm;
    }

    @Data
    public static class CompleteBody {
        private List<WorkOrder.Part> parts;
        private Double labourCost;
        private String invoiceUrl;
        private Long warrantyUntil;
        private Double odometerKm;
    }

    @Data
    public static class VerifyBody {
        private Boolean ok;
        private String note;
    }

    @Data
    public static class ReasonBody {
        private String reason;
    }

    @Data
    public static class IncidentBody {
        private IncidentType type;
        private String vehicleId;
        private String riderId;
        private Long at;
        private Double latitude;
        private Double longitude;
        private String locationText;
        private String description;
        private String injuries;
        private Boolean emergencyCalled;
        private Boolean policeReported;
        private String policeRef;
        private String insuranceRef;
        private String thirdParties;
        private String witnesses;
        private List<String> photos;
        private Double cashOnHand;
    }

    @Data
    public static class HandoverBody {
        private String toRiderId;
        private List<String> assignmentIds;
        private Double cashAmount;
        private String note;
    }

    @Data
    public static class IncidentUpdateBody {
        private String policeRef;
        private String insuranceRef;
        private IncidentStatus status;
        private String note;
    }

    @Data
    public static class IncidentCloseBody {
        private String outcome;
        private String lessons;
    }

    @Data
    public static class FuelBody {
        private String vehicleId;
        private String riderId;
        private Long at;
        private Double litres;
        private Double amount;
        private Double odometerKm;
        private String station;
        private String paymentMethod;
        private String receiptUrl;
        private Boolean fullTank;
        private String fuelRequestId;
    }

    @Data
    public static class ObservationBody {
        private String habit;
        private String note;
        private ObservationAction action;
        private Long at;
    }

    @Data
    public static class LocationPoint {
        private Double lat;
        private Double lng;
        private Double accuracy;
        private Double speed;
        private Double heading;
        private Long at;
    }

    @Data
    public static class LocationBatch {
        private List<LocationPoint> points;
    }

    @Data
    public static class DeviceBody {
        private String token;
        private String platform;
        private String appVersion;
    }
}
