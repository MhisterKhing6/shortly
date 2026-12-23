# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Technology Stack

- **Framework**: Spring Boot 4.0.0
- **Java Version**: 21
- **Build Tool**: Maven
- **Database**: MongoDB (with Spring Data MongoDB)
- **Security**: JWT-based authentication (jjwt 0.11.5)
- **API Documentation**: SpringDoc OpenAPI 2.7.0
- **SMS Notifications**: MNotify API
- **File Storage**: Cloudflare R2 (S3-compatible, accessed via the AWS SDK v2 `software.amazon.awssdk:s3` client with an endpoint override — not AWS S3) for parcel images, uploaded as base64 at parcel creation
- **GPS Tracking**: Jimi IoT / TrackSolid Pro API (`JimiApiService`) for rider device location/track lookups, called via `WebClient`
- **Email**: Mailtrap Sending API (REST, via `WebClient` — not SMTP) for company-verification and new-user-credentials emails, sent from `EmailServiceImplementation`
- **Libraries**: Lombok, Spring WebFlux, AspectJ, BCrypt

## Build and Development Commands

```bash
./mvnw spring-boot:run          # Run the application
./mvnw clean package -DskipTests  # Build (packaging only)
./mvnw test                     # Run all tests
./mvnw test -Dtest=ClassName    # Run a specific test class
```

## Application Configuration

### Required environment variables (see .env)
- `MONGO_URL`: MongoDB connection string
- `MNOTIFY_API`: MNotify API key for SMS notifications
- `JWT_ACCESS_KEY`: Secret key for JWT access tokens
- `JWT_REFRESH_KEY`: Secret key for JWT refresh tokens (note: typo in application.yml as `JWT_REFERESH_KEY`)
- `JWT_EXPIRATIONTIME`: JWT expiration time in milliseconds
- `FRONTEND_HOST`: Frontend server URL for CORS
- `R2_ACCOUNT_ID`: Cloudflare account ID (used to build the R2 S3-compatible endpoint)
- `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY`: R2 API token credentials (not AWS IAM keys)
- `R2_BUCKET`: R2 bucket for parcel images (default `mnm-parcel-images`)
- `R2_PUBLIC_BASE_URL`: Public base URL for serving uploaded images — an `r2.dev` subdomain or a custom domain bound to the bucket (R2 buckets aren't publicly readable by default)
- `APP_FRONTEND_URL`: frontend address used in email/SMS links (falls back to `FRONTEND_HOST`)
- `GOOGLE_MAPS_API_KEY` (road distances for delivery pricing; optional), `PAYSTACK_SECRET_KEY` (customer delivery booking), `RECEIVER_ARRIVAL_SMS` (default false)
- `JIMI_APP_KEY`, `JIMI_APP_SECRET`, `JIMI_USER_ID`, `JIMI_USER_PASSWORD_MD5`: Jimi/TrackSolid GPS API credentials (`JIMI_BASE_URL` has a default)
- `MAILTRAP_API_TOKEN`: Mailtrap Sending API token (`MAILTRAP_API_URL`, `MAILTRAP_FROM_NAME` have defaults)
- `MAIL_FROM`: sender email address for outbound mail (default `no-reply@shortly.com`)
- `R2_STORAGE_BUCKET`: R2 bucket for Storage Hub item photos (default: the parcel-images bucket, `R2_BUCKET`). Photos sit under `storage/<companyId>/<uuid>` and the app only hands out 5-minute signed links; set this to a private bucket to keep them off the public domain
- Contact-centre calls (optional; calls through the system stay off until set and switched on in settings): `AT_USERNAME`, `AT_API_KEY` (Africa's Talking), `AT_HOOK_SECRET` (≥ 24 random characters, part of every callback address — never log it), `TELEPHONY_PUBLIC_BASE_URL` (this backend's public address including `/shortly`), `TELEPHONY_HOLD_MUSIC_URL` (optional), `R2_CC_BUCKET` (bucket for recordings/voicemail, defaults to `R2_STORAGE_BUCKET`, then `R2_BUCKET`), `shortly.cc.sms-inbound-secret` (≥ 24 chars, for SMS satisfaction replies)
- `FIREBASE_SERVICE_ACCOUNT_JSON` (optional): service-account key of the client's Firebase project (the JSON, base64 of it, or a file path). Unset = no push; riders get SMS instead

### Server configuration
- Base context path: `/shortly` — all endpoints are prefixed with it
- Swagger UI: `/shortly/swagger-ui/index.html`
- Health: `/shortly/health`

## Architecture Overview

Parcel and delivery management system for a courier service. Standard Spring Boot layered architecture: Controller → Service (interface + impl) → Repository → MongoDB.

### Business Domain

- **User roles**: ADMIN, RIDER, FRONTDESK, MANAGER, CALLCENTER, VENDOR, CUSTOMER, STORAGE (`CUSTOMER` is declared but not currently referenced anywhere — unused scaffolding; `STORAGE` is a Storage-Hub-only login with no office)
- **Parcel types** (`ParcelTypes` enum): `PARCEL`, `ONLINE`, `PICKUP`, `TRANSFER` (office-to-office transfer, set on vendor parcel creation). Independent boolean flags on `Parcel` further classify a parcel: `isPOD` (payment on delivery), `homeDelivery`
- **Flow**: Parcels registered at front desk (or by a vendor) → assigned to riders → delivered → reconciled
- **DriverReconcilation**: Tracks inbound cost per rider across deliveries. Created/updated when a parcel with `inboundCost > 0` is saved. `ParcelInfo` (embedded snapshot) is built **after** `parcelRepository.save()` so the parcel already has its generated ID.
- **Call center**: Follows up on delivered parcels — updates `callOutCome` (REACHED/UNREACHABLE) and `hasCallCenterSpokenToClient`. Role `CALLCENTER` shares read/update access to these endpoints alongside `ADMIN`/`MANAGER` (see `ParcelServiceImplementation`'s call-center methods). `POST /api-call-center/sms` (`BulkSmsService`) sends one plain, non-OTP SMS to a list of numbers through MNotify. It runs synchronously, unlike the `@Async` `SMSNotification`, and returns MNotify's answer. Numbers are normalised to `+<country code>`.
- **UserAction**: AOP-based audit log. Every controller method annotated with `@TrackUserAction` auto-saves a `UserAction` document (userId, userName, userEmail, officeId, action, description) via `UserActionAspect`.
- **Embedded snapshot pattern**: lightweight value objects (`OfficeInfo`, `ParcelInfo`, `RiderInfo`) are copied onto parent documents at the moment of the relevant transition (assignment, reconciliation) rather than referenced live — avoids joins but means the snapshot can drift from the source document if the source changes later.
- **Parcel images**: `ParcelRequest.images`/`VendorParcelRequest.images` (base64 strings) are uploaded to Cloudflare R2 via `R2Service.uploadImages(...)` during parcel creation in `ParcelServiceImplementation`, and the resulting URLs (built from `r2.public-base-url` + object key) are stored on `Parcel.imageUrls`, then copied into `ParcelInfo.imageUrls` at rider-assignment time.
- **Barcode**: `Parcel.barCode` is unique+sparse; `BarcodeGenerator` auto-generates `PARCEL-<year>-<seq>` codes from an atomic per-year counter (`model/Counter.java`) unless the caller supplies their own unique value. No barcode/QR scanning endpoint exists yet — despite the "barcode and qr code" commit title, no QR functionality was actually added.
- **Vendor ("partner") flow**: `VENDOR` users register/track their own parcels without an `officeId` (identified by phone number instead, stored as `Parcel.vendorId`) via `VendorController` (`/api-vendor`), gated with `@PreAuthorize("hasRole('VENDOR')")` on the service methods.
- **Fuel requests**: Riders submit fuel requests (`POST /api-rider/fuel-request`); front desk/manager approve or reject with an amount (`PUT /api-frontdesk/fuel-request/{id}`). Model has a typo'd field `fuleStationPhoneNumber`.
- **Company registration flow**: `CompanyController`/`CompanyServiceImplementation` register a `Company` (collection `companies`) in a disabled state, save an `EmailVerificationToken` (collection `email_verification_tokens`, via `EmailVerificationTokenRepository`), and email a verification link through `EmailServiceImplementation`. Only on `POST /api-company/verify-email` is the company enabled and its ADMIN `User` created. **Do not confuse this with `VerificationToken`/`VerificationTokenRepository`** (collection `verification_tokens`) — that one is unrelated, used by `UserService.requestPasswordReset`/`resetPassword` for SMS-based OTP password resets (5-minute expiry).

### Controllers and their routes

| Controller | Base path | Roles |
|---|---|---|
| `UserController` | `/api-user` | Public (login/register) + authenticated |
| `AdminController` | `/api-admin` | ADMIN, MANAGER (includes admin/rider-performance dashboards) |
| `FrontDeskController` | `/api-frontdesk` | FRONTDESK, MANAGER, ADMIN (includes fuel-request approval) |
| `RiderController` | `/api-rider` | RIDER (includes fuel-request submission) |
| `OfficeController` | `/api/offices` | Authenticated |
| `ReceiverController` | `/api-receiver` | Authenticated |
| `CallCenterController` | `/api-call-center` | ADMIN, MANAGER, CALLCENTER |
| `VendorController` | `/api-vendor` | VENDOR |
| `TrackingController` | `/api-tracking` | Public tracking endpoint (`/api-tracking/*/track`) + role-gated status/assignment updates |
| `CompanyController` | `/api-company` | Public (`register`, `verify-email`, `resend-verification`) |
| `ModuleAccessController` | `/api-admin` (`/users/{id}/modules`, `/companies/{id}/products`, `/modules/migrate`) | ADMIN (own company), SUPERADMIN for products/migrate |
| `StorageController` | `/api-storage` | Storage roles (see Storage Hub) |
| `StoragePublicController` | `/api-storage/public/receipts/{token}` | Public, rate-limited per IP |
| `ContactCentreController` | `/api-call-center/contact` | CALLCENTER (agents), MANAGER/ADMIN (supervisors); module CONTACT_CENTRE |
| `ReturnsController` | `/api-frontdesk/returns` | FRONTDESK, MANAGER (station from the token; fee setting managers only) |
| `TelephonyHookController` | `/api-call-center/telephony/hooks/{provider}/{secret}/{kind}`, `/api-call-center/sms/inbound/{secret}` | Public, checked by the secret in the path |

### Key cross-cutting patterns

**Getting the logged-in user's officeId** (used widely across services):
```java
Authentication auth = SecurityContextHolder.getContext().getAuthentication();
User user = (User) auth.getPrincipal();
String officeId = (user.getOfficeIds() != null && !user.getOfficeIds().isEmpty())
    ? user.getOfficeIds().get(0) : null;
```

**Paginated queries with optional filters** use `MongoTemplate` + `Criteria` list + manual `skip/limit` (not Spring Data's `Pageable` on the repository), then wrap in `PageImpl`. See `ParcelServiceImplementation` for the canonical example.

**`@PreAuthorize`** is used on service methods (not controllers) to enforce role access.

**`UserService`** has a manual constructor (not `@AllArgsConstructor`) — add new dependencies to both the field list and the constructor.

**Registration branches on role**: `UserService.register()` requires and validates `officeId` for every role except `VENDOR` (which has no office affiliation and is tracked by phone number instead); registering a `MANAGER` also sets them as their office's manager.

**Company scoping (multi-tenant)**: every read and every by-id write must stay inside the caller's company. Lists filter on `companyId`; a record fetched by id goes through `CurrentUser.requireCompany(record.getCompanyId(), "... not found")` (404, so another company's ids reveal nothing). Admins skip station checks but never company checks. Records without a `companyId` field are matched through their station (fuel requests) or carry one now (`Contacts.companyId`, `FuelRequest.companyId`). Endpoints under the public `/api-user/**` path that return company data (`/contacts`, `/shelf/office/{id}`, `/assignment/resend-confirmation-code/{id}`) call `CurrentUser.get()`, so anonymous callers get a 401.

**Manager office scoping**: `utils/CurrentUser.scopedOfficeId(requested)` forces MANAGER callers to their own office (admins get the requested office, null = all); `CurrentUser.requireRiderInScope(rider)` 403s a manager asking about another office's rider. Used by the dashboards and all rider-tracking endpoints.

**Parcel delivery pin**: `Parcel`/`ParcelInfo` carry `receiverLatitude/Longitude/LocationName/PlaceId/LocationSource` (all nullable). On `PUT /parcel/{id}`, `ParcelUpdateRequest`'s location setters set `receiverLocationProvided` so an absent field means "leave as is" and an explicit null means "clear"; a changed pin is copied onto open assignments and marks their `routePlan.stale`. Validation (incl. Ghana bounds, toggle `shortly.delivery-location.restrict-to-ghana`) is in `DeliveryLocationValidator`.

**Pickup requests (PICKUP_REQUESTS_BACKEND)**: a `PICKUP` parcel is collected from the sender by the rider, then delivered. On a PICKUP parcel `pickedUp` means "collected by the rider, still on its way"; on any other parcel it means "collected at the counter" (finished). Use `utils/PickupRules.collectedAtCounter(p)`, not `isPickedUp()`, wherever "finished" is meant. The rider's `PICKED_UP` status sets `pickedUp` on the parcel and its assignment line and keeps the assignment open. Route plans may hold a `pickup:<parcelId>` stop before `<parcelId>`; it's kept as sent, dropped with its parcel, and counted towards that parcel's trip-cost share. `GET /api-rider/assignments` refills open pickup lines' pickup fields from the parcel (not saved); `GET /api-frontdesk/parcels/home-delivery` also lists pickup requests not marked home delivery.

**Returns to the sender (RETURNS_BACKEND_SPEC)**: `controller/ReturnsController`, `service/returns`, `model/returns` (collections `parcel_returns`, `parcel_return_settings`). Rules are the pure `ReturnRules` (unit-tested), the backend copy of the frontend's `returnRules.ts` (startBlocker, step table, form problems, readyText); change both together. Two different things: `Parcel.returned` (a rider brought it back; set on the rider's RETURNED, cleared by "Deliver again"; legacy parcels count when `returnCount > 0`) and `Parcel.returnToSender {returnId, status}` (a `ParcelReturn` is open or handed over; null when cancelled). Never reuse `returned` for a return to the sender. Steps move with a conditional update on the return's `status` (two clicks = one change + 409) and mirror the status on the parcel in the same transaction; only the station holding the parcel may record a step (else 409). While `returnToSender` is set: assign-parcels and `/parcel/picked-up` answer 409, home-delivery and the dashboard's "ready" count leave it out, customer booking is refused; the parcel never becomes delivered or picked up. Handover with a fee validates the payment like the counter (`CounterPickupRules.validatePayment`, amount due from the return) and adds a `counter_collections` row (`source: RETURN`) for the handing-over station in the same transaction. The driver's fee line becomes READY (`RETURNED_TO_SENDER`) at handover via `DriverFeeLineService.markReturnedToSender` (PAID/ON_HOLD unchanged). The sender's text (`BulkSmsService.sendText`, synchronous) goes after the step is saved; `senderTextedAt` stays null when it fails. Contact centre: a REFUSED outcome sets `Parcel.refusedAt/refusalDetail`; starting a return closes the parcel's open tasks (`ReturnService.ReturnStarted` event, `CcParcelSync`).

**Delivery / off-task checks**: rules live in the pure `service/tracking/DeliveryCheckAnalyzer` (unit-tested; thresholds in `TrackingRules`, overridable via `shortly.tracking.*`). They mirror the frontend's `trackUtils.ts` — change both together. `DeliveryCheckService` feeds it from Jimi, assignments, office coordinates and saved route plans. When a rider marks DELIVERED/RETURNED, the GPS position is captured on the `ParcelInfo` (`marked*` fields); GPS failures never block the status update.

**Counter pickups and cash-up (Part L)**: `POST /parcel/picked-up` with `amountPaid` records a `CounterCollection` (one per parcel, 409 on repeat) via `CounterService.recordPickup`. The server recomputes amount due with `CounterPickupRules` (inbound + storage + pickup fee + POD item value; delivery cost isn't charged) and rejects a sent `amountDue` more than GHC 0.01 off. Days are station-local (`BusinessDay`, Africa/Accra). Once a day's `CounterCashup` exists it's never edited: later counter money and driver cash go to the next open day, and corrections are appended as adjustments. Expected cash = counter cash − driver cash payouts − driver cash advances.

**Driver payments (Part M)**: `DriverAssignment` is the driver *fee line*. `state` (WAITING → READY → PAID, or ON_HOLD / NOT_PAYABLE) replaces `payed`, which is kept equal to `state == PAID` for old clients. Lifecycle hooks live in `DriverFeeLineService`: READY on counter pickup or rider reconciliation (or at intake when the station's `driverPayPolicy` is ON_ARRIVAL), and NOT_PAYABLE on parcel delete or status REVERSED. Payouts (`DriverPaymentService`) claim lines with a conditional update rather than a transaction (no Mongo transaction manager is configured), and roll back the claim on failure. Drivers are matched by phone normalised with `PhoneNumberUtils.normalizeGhana`. `Parcel.driverRecordId` links to `Driver`; the older `Parcel.driverId` is unrelated. Run `POST /api-admin/driver-payments/migrate` once after deploying, so legacy fee lines get a driver and a state.

**Transactions and retries**: `MongoTransactionConfig` provides a `TransactionTemplate` (needs a replica set; Atlas is one). Parcel assignment, driver payouts/reversals, vendor batches, POD payouts and customer bookings run in transactions and also use conditional updates (`Parcel.activeAssignmentId`, fee-line `state`/`payoutId`), so a concurrent duplicate gets a 409. `IdempotencyService` backs the `Idempotency-Key` header (24 h, collection `idempotency_keys`). Indexes for these collections are created by `config/IndexInitializer` at startup — `auto-index-creation` is off, so `@Indexed`/`@CompoundIndex` alone create nothing.

**JSON quirks (Jackson 3 under Spring Boot 4)**: `spring.jackson.deserialization.fail-on-null-for-primitives` is false so request bodies may omit primitive fields. A Lombok boolean named `isX` serialises as `X` (e.g. the POD flag is `"POD"`); `ParcelRequest`/`VendorParcelRequest` accept `POD`, `pod` and `isPOD`. Unreadable bodies return a JSON 400 (`/error` is permitted, otherwise errors surface as an empty 403).

**Public customer data**: `/api-user/parcel-search`, `/api-user/customer-links/{token}` and `/api-tracking/*/track` return `CustomerViews.CustomerParcel` only — never return a `Parcel` entity from a public endpoint.

**Fleet & rider operations (SOP Volume 7)**: `controller/fleet`, `service/fleet`, `model/fleet`. Manager (`/api-frontdesk/fleet`) and admin (`/api-admin/fleet`) paths share `StaffFleetEndpoints`; the rider app uses `RiderFleetController` (`/api-rider/fleet/...`, plus `/api-rider/locations` and `/api-rider/devices`). Scope comes from the caller's role in `FleetAccess`, not from the path: managers see only their station, and records of another station return 404. Rules the frontend also applies (the 32-item checklist, disposition, readiness, after-hours window) live in the pure `FleetRules` (unit-tested) and mirror the frontend's `fleetRules.ts`; change both together. Every fleet write adds a vehicle event (`FleetEventService`). Fleet records are never deleted. Refs `DF-`/`WO-`/`IN-` come from the `counters` collection. The **assignment gate** (`InspectionService.assignmentGate`, called from `assign-parcels` and from reassignment) only applies at stations that have vehicles on the register, so stations that haven't adopted fleet keep working. `shortly.fleet.assignment-gate=false` turns it off. Incident handover records the cash on `Incident.handover` (`ledgerApplied=false`); the move in the driver-money ledger is not done yet. Rider notifications go through `RiderNotifier`: push when the rider has a registered device and Firebase is configured, otherwise SMS.

**People & HR (SOP Volume 9, spec + round-2 handout)**: `controller/people`, `service/people`, `model/people` (collections `people_*`). Manager (`/api-frontdesk/people`) and HQ (`/api-admin/people`) paths share `StaffPeopleEndpoints`; every staff member has My HR at `<own API>/people/me` (`MePeopleEndpoints`, mounted under `/api-rider`, `/api-call-center`, `/api-frontdesk` and `/api-admin`). `PeopleAccess` scopes by role: managers see only their station and never see pay (`monthlySalary`, `allowances`, `salaryHistory` come back null) or grievances routed to HQ (403 on direct access). Rules live in the pure `PeopleRules` (unit-tested), the backend copy of the frontend's `peopleRules.ts`. Its constants (onboarding items, competencies, required documents, probation areas, clearance items, default scorecards) were written from the spec, which names them without listing them; check them against `peopleRules.ts`. Existing logins get an employee record on first use (`PeopleCore.employeeForUser` / `syncUsers`, linked by `userId`). Every write adds a timeline line, and nothing is deleted except by `dispose` of an archived file past retention, which keeps a tombstone. **Assignment gate**: `PeopleGate` runs before the fleet gate on assign-parcels, reassignment and incident handover. Availability (leave, suspension, exit, past the final day, no access) always blocks. The training check applies only after HQ has saved the HR rules (`PeopleSettings.saved`), so existing riders aren't all blocked on deploy; `shortly.people.training-gate=false` turns it off. A rider going online (`PUT /api-rider/rider-status`, not OFFLINE) clocks them in. Nightly and weekly jobs are in `PeopleJobs`. **Dates**: date-only HR fields are stored as `yyyy-mm-dd` but annotated `@EpochDay`, so the API sends epoch ms (start of the day, Africa/Accra) and accepts epoch ms or `yyyy-mm-dd`. Attendance `date`, leave `from`/`to`, report dates and periods are not annotated and stay `yyyy-mm-dd`. Annotate any new date-only field the same way, with the matching `@Schema(type = "integer", format = "int64")`. A manager asking for another station's record gets 403 (`PeopleAccess.requireStation`), not 404, because the app reads a 404 as "HR isn't on the server".

**Module access**: `Company.products` (what the company bought: PARCEL, HR, CONTACT_CENTRE, STORAGE) and `User.modules` (what a person may open; null = their role's module, never stored for ADMIN). Rules are the pure `utils/ModuleAccess` (unit-tested): `need(path)` maps a path to a module, `effective(...)` works out what a person has. `config/ModuleAccessInterceptor` 403s requests outside them (JSON `{message, data:null}`); `/api-*/people/me` only needs the company to have HR, and admin pages for users/modules stay open. A company with `products == null` is legacy and keeps today's behaviour (login returns no `products`/`modules`, Storage is denied). Products are cached 30 s (`CompanyProductsCache`). Run `POST /api-admin/modules/migrate` once after deploying.

**Storage Hub (STORAGE_HUB_BACKEND_SPEC / SRS v0.1)**: `controller/storage`, `service/storagehub`, `model/storage` (collections `storage_*`). Rules are the pure `StorageRules` (unit-tested), the backend copy of the frontend's `storageRules.ts`; change both together. Storage roles (INTAKE, STOREKEEPER, RELEASE, SUPERVISOR, ADMIN, AUDITOR) come from `storage_staff`, else defaults in `StorageAccess` (company ADMIN = storage ADMIN everywhere, always: a Staff entry can add roles but never remove ADMIN or switch them off, and `StorageAdminGrant` repairs old entries when Storage is switched on, on the migration and on the Staff list; MANAGER = all but ADMIN/AUDITOR at facilities linked to their office). Item photos go to `r2.storage-bucket` (by default the parcel-images bucket, under `storage/<companyId>/`) with EXIF/GPS stripped (`ImageMetadataStripper`) and are served as 5-minute presigned links (`R2Config.r2Presigner`). Releases claim each item with a conditional update inside a transaction; release codes are BCrypt-hashed in `storage_otps`. Booking creation is idempotent on `companyId + idempotencyKey`. Events (`storage_events`) and `storage_audit` are append-only. The public receipt (`rc_` token) returns only the allowed fields and expires 90 days after the booking closes. Reminder/overdue SMS run hourly from `StorageJobs` (`shortly.storage.reminder-cron`). Readable labels (`StorageLabels`) are added in the controller: `itemRefs`/`bookingRef` on exceptions and `bookingRef` on approvals (stored on new records, filled on read for old ones), and `locationNames` plus line `locationPath`/`recordedPath`/`foundPath`/`category`/`description` on stock counts (not stored); report lines store the item `status` when the count finishes. A request to `/api-storage/**` with no token gets 401 (other paths keep Spring's 403).

**Contact centre (CONTACT_CENTRE_BACKEND_SPEC + TELEPHONY_SPEC)**: `controller/cc`, `service/cc`, `service/cc/telephony`, `model/cc` (collections `cc_*`). Rules are the pure `CcRules` (unit-tested), the backend copy of the frontend's `ccRules.ts`/`ccCalls.ts`; change both together. Roles: CALLCENTER = agent (sees own work), MANAGER = station supervisor (other station → 403), ADMIN/SUPERADMIN = HQ. Queue work (`cc_tasks`) is created by `CcParcelSync` (AfterSave listeners on `Parcel` and `DeliveryAssignments`), `CcJobs` (every 5 min) and outcomes; tasks dedupe on `sourceKey`. Claims and offers use conditional updates. Outcomes (`CcOutcomeService`) apply the disposition effects to parcels/tickets in a transaction; SMS go out after commit (`CcCore.afterCommit`). **Calls**: provider behind `TelephonyProvider` (only `AfricasTalkingProvider` today; it can't hang up/hold/send digits by API — the browser kit does). Browser agents dial the call id; our voice hook looks the call up by it (`clientDialedNumber`). Incoming calls are queued with `<Enqueue name=callId>` and offered one agent at a time (`CcRouting`; agent becoming AVAILABLE triggers an offer through `CcCore.onAgentAvailable`); an agent's answer is bridged with `<Dequeue>`. Call status only moves forward (`CcRules.canMove`). Recordings/voicemail are copied into the private R2 bucket (`CcRecordingStore`) and streamed through the API; provider links are never stored. Live events go over the WebSocket `/ws/contact` (first frame `{"type":"auth","token":…}` within 5 s; in-memory hub `CcEvents`, single instance only); `GET /agents/me` is the polling fallback. `TelephonyJobs` expire offers (5 s), close stuck calls (1 min) and delete recordings past retention nightly.

**Phone GPS**: rider location and track (`RiderTrackingService`) return the newer of the tracker and phone positions (`source: TRACKER|PHONE`), and fill tracker gaps longer than 5 minutes with phone points. Riders without a tracker get their phone position instead of a 422.

**Jimi GPS calls** go through `JimiTokenService` first (caches/refreshes an OAuth token in the `jimi_access_tokens` collection, singleton doc id `"jimi-token"`) before `JimiApiService` signs (MD5) and sends the actual location/track request — never call the Jimi REST API without going through the token service.

### Authentication & Security

- Phone number is the username for authentication
- JWT required for all endpoints except `/api-user/**`, `GET /api-storage/public/**`, `/api-call-center/telephony/hooks/**`, `/api-call-center/sms/inbound/**`, `/ws/**` (token sent in the first frame), `/api-company/register`, `/api-company/verify-email`, `/api-company/resend-verification`, `/health/**`, `/swagger-ui/**`, `/v3/api-docs/**`, `/api-tracking/*/track`
- Stateless sessions (no server-side session storage)

## Database

### MongoDB collections
- `users`, `parcelss` (note double-s), `delivery_assignmentsss` (note triple-s)
- `offices`, `locations`, `shelves`
- `reconcilations`, `driver_reconcilations`
- `rider_status`, `verification_tokens`, `contacts`, `user-actions`
- `fuel_requests`, `jimi_access_tokens`
- `counter_collections`, `counter_cashups`, `drivers`, `driver_trips`, `driver_payouts`, `driver_adjustments`, `driverAssignment` (fee lines), `counters` (sequences: barcodes, payout receipt numbers)
- `idempotency_keys`, `customer_access`, `customer_delivery_requests`, `delivery_pricing_tables`, `delivery_quotes`, `distance_cache`, `driver_payment_issues`, `vendor_applications`
- `parcel_returns` (one open per parcel: unique sparse `openParcelId`), `parcel_return_settings` (`_id` = officeId)
- `companies`, `email_verification_tokens` (company registration flow — distinct from `verification_tokens`, see above)
- Fleet: `fleet_settings`, `fleet_vehicles`, `fleet_vehicle_events`, `fleet_documents`, `fleet_transfers`, `fleet_disposals`, `fleet_inspections`, `fleet_checkouts`, `fleet_defects`, `fleet_work_orders`, `fleet_incidents`, `fleet_fuel`, `fleet_observations`
- People & HR: `people_settings`, `people_employees`, `people_documents`, `people_salary_changes`, `people_timeline`, `people_training`, `people_training_sessions`, `people_probations`, `people_attendance`, `people_attendance_reports`, `people_leave`, `people_reviews`, `people_kpi_plans`, `people_recognitions`, `people_cases`, `people_movements`, `people_exits`, `people_critical_roles`, `people_retaliation_watch`, `people_pay_adjustments`, `people_payroll_months`, `people_disposals`, `people_alerts`
- Storage Hub: `storage_facilities`, `storage_locations`, `storage_customers`, `storage_bookings`, `storage_items`, `storage_photos`, `storage_events`, `storage_authorisations`, `storage_otps`, `storage_payments`, `storage_receipts`, `storage_incidents`, `storage_overrides`, `storage_counts`, `storage_staff`, `storage_audit`, `storage_job_runs`
- Contact centre: `cc_settings`, `cc_tasks`, `cc_interactions`, `cc_tickets`, `cc_qa_reviews`, `cc_agents`, `cc_agent_status_log`, `cc_articles`, `cc_templates`, `cc_access_log`, `cc_calls`, `cc_phone_lines`, `cc_provider_events` (30-day TTL)
- Rider app: `rider_locations` (phone GPS, `_id` = `riderId_at`, 90-day TTL), `rider_devices` (FCM tokens, `_id` = token)

### Indexes
- **Parcel**: `office_delivered_idx`, `office_homedelivery_idx`, `office_called_idx`, `search_parcels_idx`
- **DeliveryAssignments**: `rider_status_idx`, `office_status_idx`, `office_payed_idx`, `rider_phone_status_idx`, `office_assigned_idx`

## Known Issues / Gotchas

- **Collection name typos**: `parcelss`, `delivery_assignmentsss` — do not rename, data is already stored there
- **`JWT_REFERESH_KEY`** typo in `application.yml` — env var is `JWT_REFRESH_KEY` but the yml key is misspelled
- **`UnAthorizeException`** typo — do not rename, it's referenced in multiple places
- **`UserAction.userEmai`** field — missing trailing 'l', already in production data
- **`RateLimitFilter`** — entire class body is commented out; the bucket4j dependency was removed. Do not re-add `bucket4j_jdk17-core` — it uses `java.lang.foreign.Linker` which is a preview API in Java 21 and breaks Lombok annotation processing
- **IDE auto-import risk**: IDEs may auto-import `java.lang.foreign.Linker` — if the build fails with `java.lang.foreign.Linker is a preview API`, check `ParcelServiceImplementation.java` line 3 for a stray import
- **Lombok `annotationProcessorPaths`** in `pom.xml` requires `<version>${lombok.version}</version>` explicitly, otherwise `maven-compiler-plugin 3.14.x` cannot resolve Lombok and all `@Data`/`@Builder` methods are missing at compile time
- **R2 credentials are R2 API tokens, not AWS keys** — `R2Config` uses `StaticCredentialsProvider` with `r2.access-key-id`/`r2.secret-access-key`; don't try to wire AWS IAM/`DefaultCredentialsProvider` here, R2 doesn't support it
- **`r2.public-base-url` must be set** for uploaded image URLs to actually resolve — R2 buckets aren't publicly readable by default the way S3 buckets can be; without a bound `r2.dev` subdomain or custom domain, `Parcel.imageUrls` will contain URLs that 401/404
- **`FuelRequest.fuleStationPhoneNumber`** typo — do not rename, mirrors the pattern of other known field-name typos in this codebase

## Lombok Usage

- `@Data` for getters/setters/equals/hashCode/toString
- `@Builder` + `@NoArgsConstructor` + `@AllArgsConstructor` together on DTOs
- `@Builder.Default` on fields with default values in `@Builder` classes
- Classes with manual constructors (like `UserService`) cannot use `@AllArgsConstructor` — add fields to both the field declaration and the constructor body
