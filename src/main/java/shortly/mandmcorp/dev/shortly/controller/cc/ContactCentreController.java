package shortly.mandmcorp.dev.shortly.controller.cc;

import java.util.List;
import java.util.Map;

import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import shortly.mandmcorp.dev.shortly.model.cc.*;
import shortly.mandmcorp.dev.shortly.service.cc.*;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.CcCallService;
import shortly.mandmcorp.dev.shortly.service.cc.telephony.CcPhoneLineService;

/**
 * Contact centre (CONTACT_CENTRE_BACKEND_SPEC 4 and CONTACT_CENTRE_TELEPHONY_SPEC 6). The module guard requires
 * CONTACT_CENTRE; the services check the caller's role, company and station.
 */
@RestController
@RequestMapping("/api-call-center/contact")
@Tag(name = "Contact centre", description = "Call-centre queue, tickets, QA and calls")
@SecurityRequirement(name = "Bearer Authentication")
public class ContactCentreController {

    private final CcTaskService tasks;
    private final CcTicketService tickets;
    private final CcOutcomeService outcomes;
    private final CcCustomerService customers;
    private final CcBoardService board;
    private final CcQaService qa;
    private final CcAdminService admin;
    private final CcCallService calls;
    private final CcPhoneLineService lines;

    public ContactCentreController(CcTaskService tasks, CcTicketService tickets, CcOutcomeService outcomes, CcCustomerService customers,
                                   CcBoardService board, CcQaService qa, CcAdminService admin, CcCallService calls, CcPhoneLineService lines) {
        this.tasks = tasks;
        this.tickets = tickets;
        this.outcomes = outcomes;
        this.customers = customers;
        this.board = board;
        this.qa = qa;
        this.admin = admin;
        this.calls = calls;
        this.lines = lines;
    }

    // ---- Settings ----
    @GetMapping("/settings")
    public CcSettings settings() { return admin.settings(); }

    @PutMapping("/settings")
    public CcSettings saveSettings(@RequestBody CcSettings in) { return admin.saveSettings(in); }

    // ---- Agents ----
    @GetMapping("/agents")
    public List<Map<String, Object>> agents(@RequestParam(required = false) String officeId) { return board.agents(officeId); }

    @GetMapping("/agents/me")
    public Map<String, Object> me() { return board.me(); }

    public record StatusInput(String status) {}

    @PutMapping("/agents/me/status")
    public Map<String, Object> setStatus(@RequestBody StatusInput in) { return board.setStatus(in == null ? null : in.status()); }

    @PutMapping("/agents/me/device")
    public CcAgent.Device device(@RequestBody CcCallService.DeviceInput in) { return calls.device(in); }

    // ---- Queue and tasks ----
    @GetMapping("/queue")
    public CcTaskService.QueueView queue(@RequestParam(required = false) String officeId, @RequestParam(required = false) String kind,
                                         @RequestParam(defaultValue = "false") boolean mine) {
        return tasks.queue(officeId, kind, mine);
    }

    public record NextInput(String officeId, String kind) {}

    @PostMapping("/queue/next")
    public ResponseEntity<CcTask> next(@RequestBody(required = false) NextInput in) {
        CcTask t = tasks.next(in == null ? null : in.officeId(), in == null ? null : in.kind());
        return t == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(t);
    }

    @PostMapping("/tasks")
    public CcTask createTask(@RequestBody CcTaskService.NewTask in) { return tasks.createManual(in); }

    @GetMapping("/tasks/{id}")
    public CcTask task(@PathVariable String id) { return tasks.get(CcAccess.caller(), id); }

    @PostMapping("/tasks/{id}/claim")
    public CcTask claim(@PathVariable String id) { return tasks.claim(id); }

    @PostMapping("/tasks/{id}/release")
    public CcTask release(@PathVariable String id) { return tasks.release(id); }

    public record ReasonInput(String reason) {}

    @PostMapping("/tasks/{id}/cancel")
    public CcTask cancel(@PathVariable String id, @RequestBody ReasonInput in) { return tasks.cancel(id, in == null ? null : in.reason()); }

    @PostMapping("/tasks/{id}/attempts")
    public CcOutcomeService.AttemptResult attempt(@PathVariable String id, @RequestBody CcOutcomeService.AttemptInput in) {
        return outcomes.attempt(id, in);
    }

    @PostMapping("/inbound")
    public CcOutcomeService.AttemptResult inbound(@RequestBody CcOutcomeService.InboundInput in) { return outcomes.inbound(in); }

    // ---- Customers, messages, interactions ----
    @GetMapping("/customers/lookup")
    public List<CcCustomerService.LookupHit> lookup(@RequestParam String q) { return customers.lookup(q); }

    @GetMapping("/customers/{phone}")
    public CcCustomerService.Customer360 customer(@PathVariable String phone) { return customers.customer(phone); }

    @PostMapping("/messages")
    public CcInteraction message(@RequestBody CcCustomerService.MessageInput in) { return customers.message(in); }

    @GetMapping("/interactions")
    public List<CcInteraction> interactions(@RequestParam(required = false) String agentId, @RequestParam(required = false) Long from,
                                            @RequestParam(required = false) Long to, @RequestParam(required = false) Boolean reached,
                                            @RequestParam(required = false) Boolean reviewed, @RequestParam(required = false) String officeId) {
        return customers.interactions(agentId, from, to, reached, reviewed, officeId);
    }

    // ---- Tickets ----
    @GetMapping("/tickets")
    public List<CcTicket> tickets(@RequestParam(required = false) String status, @RequestParam(defaultValue = "false") boolean mine,
                                  @RequestParam(required = false) String category, @RequestParam(required = false) String officeId,
                                  @RequestParam(required = false) String q) {
        return tickets.list(status, mine, category, officeId, q);
    }

    @PostMapping("/tickets")
    public CcTicket createTicket(@RequestBody CcTicketService.NewTicket in) { return tickets.create(in); }

    @GetMapping("/tickets/{id}")
    public CcTicketService.TicketDetail ticket(@PathVariable String id) { return tickets.detail(id); }

    @PostMapping("/tickets/{id}/notes")
    public CcTicket note(@PathVariable String id, @RequestBody CcTicketService.NoteInput in) { return tickets.addNote(id, in); }

    public record AssignInput(String agentId) {}

    @PutMapping("/tickets/{id}/assign")
    public CcTicket assign(@PathVariable String id, @RequestBody AssignInput in) { return tickets.assign(id, in == null ? null : in.agentId()); }

    @PutMapping("/tickets/{id}/status")
    public CcTicket ticketStatus(@PathVariable String id, @RequestBody StatusInput in) { return tickets.setStatus(id, in == null ? null : in.status()); }

    public record PriorityInput(String priority, String reason) {}

    @PutMapping("/tickets/{id}/priority")
    public CcTicket priority(@PathVariable String id, @RequestBody PriorityInput in) {
        return tickets.setPriority(id, in == null ? null : in.priority(), in == null ? null : in.reason());
    }

    public record EscalateInput(String to, String reason) {}

    @PostMapping("/tickets/{id}/escalate")
    public CcTicket escalate(@PathVariable String id, @RequestBody EscalateInput in) {
        return tickets.escalate(id, in == null ? null : in.to(), in == null ? null : in.reason());
    }

    @PostMapping("/tickets/{id}/resolve")
    public CcTicket resolve(@PathVariable String id, @RequestBody CcTicketService.ResolveInput in) { return tickets.resolve(id, in); }

    @PostMapping("/tickets/{id}/reopen")
    public CcTicket reopen(@PathVariable String id, @RequestBody ReasonInput in) { return tickets.reopen(id, in == null ? null : in.reason()); }

    public record CsatInput(Integer score, String comment) {}

    @PostMapping("/tickets/{id}/csat")
    public CcTicket csat(@PathVariable String id, @RequestBody CsatInput in) {
        return tickets.csat(id, in == null || in.score() == null ? 0 : in.score(), in == null ? null : in.comment());
    }

    // ---- Board and reports ----
    @GetMapping("/board")
    public Map<String, Object> board(@RequestParam(required = false) String officeId) { return board.board(officeId); }

    @GetMapping("/reports")
    public Map<String, Object> reports(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                       @RequestParam(required = false) String officeId, @RequestParam(required = false) String agentId) {
        return board.reports(from, to, officeId, agentId);
    }

    // ---- QA ----
    @GetMapping("/qa")
    public List<CcQaReview> reviews(@RequestParam(required = false) String agentId, @RequestParam(required = false) String status,
                                    @RequestParam(required = false) String officeId) {
        return qa.list(agentId, status, officeId);
    }

    @GetMapping("/qa/sample")
    public List<CcInteraction> sample(@RequestParam(required = false) String officeId) { return qa.sample(officeId); }

    @GetMapping("/qa/averages")
    public List<Map<String, Object>> qaAverages(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                                @RequestParam(required = false) String officeId) {
        return qa.averages(from, to, officeId);
    }

    @PostMapping("/qa")
    public CcQaReview review(@RequestBody CcQaService.NewReview in) { return qa.create(in); }

    public record CommentInput(String comment, String note) {}

    @PostMapping("/qa/{id}/acknowledge")
    public CcQaReview acknowledge(@PathVariable String id, @RequestBody(required = false) CommentInput in) {
        return qa.acknowledge(id, in == null ? null : in.comment());
    }

    @PostMapping("/qa/{id}/dispute")
    public CcQaReview dispute(@PathVariable String id, @RequestBody CommentInput in) {
        return qa.dispute(id, in == null ? null : in.note() != null ? in.note() : in.comment());
    }

    @PostMapping("/qa/{id}/decide")
    public CcQaReview decide(@PathVariable String id, @RequestBody CcQaService.Decision in) { return qa.decide(id, in); }

    // ---- Knowledge base and templates ----
    @GetMapping("/articles")
    public List<CcArticle> articles(@RequestParam(required = false) String q, @RequestParam(required = false) String kind) {
        return admin.articles(q, kind);
    }

    @PostMapping("/articles")
    public CcArticle createArticle(@RequestBody CcAdminService.ArticleInput in) { return admin.createArticle(in); }

    @PutMapping("/articles/{id}")
    public CcArticle updateArticle(@PathVariable String id, @RequestBody CcAdminService.ArticleInput in) { return admin.updateArticle(id, in); }

    @DeleteMapping("/articles/{id}")
    public ResponseEntity<Void> deleteArticle(@PathVariable String id) {
        admin.deleteArticle(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/templates")
    public List<CcTemplate> templates() { return admin.templates(); }

    @PostMapping("/templates")
    public CcTemplate createTemplate(@RequestBody CcAdminService.TemplateInput in) { return admin.createTemplate(in); }

    @PutMapping("/templates/{id}")
    public CcTemplate updateTemplate(@PathVariable String id, @RequestBody CcAdminService.TemplateInput in) { return admin.updateTemplate(id, in); }

    @DeleteMapping("/templates/{id}")
    public ResponseEntity<Void> deleteTemplate(@PathVariable String id) {
        admin.deleteTemplate(id);
        return ResponseEntity.noContent().build();
    }

    // ---- Telephony: calls ----
    @PostMapping("/telephony/token")
    public Map<String, Object> token() { return calls.token(); }

    @PostMapping("/calls/outbound")
    public Map<String, Object> outbound(@RequestBody CcCallService.OutboundInput in) { return calls.outbound(in); }

    @GetMapping("/calls")
    public List<CcCall> callList(@RequestParam(required = false) Long from, @RequestParam(required = false) Long to,
                                 @RequestParam(required = false) String agentId, @RequestParam(required = false) String direction,
                                 @RequestParam(required = false) String status, @RequestParam(required = false) String officeId,
                                 @RequestParam(required = false) String phone) {
        return calls.list(from, to, agentId, direction, status, officeId, phone);
    }

    @GetMapping("/calls/live")
    public List<CcCall> live() { return calls.live(); }

    @GetMapping("/calls/{id}")
    public CcCall call(@PathVariable String id) { return calls.get(id); }

    @PostMapping("/calls/{id}/hangup")
    public CcCall hangup(@PathVariable String id) { return calls.hangup(id); }

    public record HoldInput(Boolean on) {}

    @PostMapping("/calls/{id}/hold")
    public CcCall hold(@PathVariable String id, @RequestBody HoldInput in) { return calls.hold(id, in == null || in.on() == null || in.on()); }

    @PostMapping("/calls/{id}/accept")
    public Map<String, Object> accept(@PathVariable String id) { return calls.accept(id); }

    @PostMapping("/calls/{id}/decline")
    public CcCall decline(@PathVariable String id) { return calls.decline(id); }

    @PostMapping("/calls/{id}/recording/stop")
    public CcCall stopRecording(@PathVariable String id) { return calls.stopRecording(id); }

    public record DigitsInput(String digits) {}

    @PostMapping("/calls/{id}/digits")
    public Map<String, Object> digits(@PathVariable String id, @RequestBody DigitsInput in) { return calls.digits(id, in == null ? null : in.digits()); }

    @GetMapping("/calls/{id}/recording")
    public ResponseEntity<InputStreamResource> recording(@PathVariable String id) { return audio(calls.audio(id, false)); }

    @GetMapping("/calls/{id}/voicemail")
    public ResponseEntity<InputStreamResource> voicemail(@PathVariable String id) { return audio(calls.audio(id, true)); }

    private static ResponseEntity<InputStreamResource> audio(CcCallService.Audio a) {
        ResponseEntity.BodyBuilder b = ResponseEntity.ok().contentType(MediaType.parseMediaType("audio/mpeg"))
                .cacheControl(CacheControl.noStore());
        if (a.length() != null && a.length() >= 0) b.contentLength(a.length());
        return b.body(new InputStreamResource(a.body()));
    }

    // ---- Telephony: station numbers (HQ) ----
    @GetMapping("/phone-lines")
    public List<CcPhoneLine> phoneLines() { return lines.list(); }

    @PostMapping("/phone-lines")
    public CcPhoneLine createLine(@RequestBody CcPhoneLineService.LineInput in) { return lines.create(in); }

    @PutMapping("/phone-lines/{id}")
    public CcPhoneLine updateLine(@PathVariable String id, @RequestBody CcPhoneLineService.LineInput in) { return lines.update(id, in); }

    @DeleteMapping("/phone-lines/{id}")
    public ResponseEntity<Void> deleteLine(@PathVariable String id) {
        lines.delete(id);
        return ResponseEntity.noContent().build();
    }
}
