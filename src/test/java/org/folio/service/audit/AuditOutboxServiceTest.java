package org.folio.service.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.folio.CopilotGenerated;
import org.folio.dao.audit.AuditOutboxEventLogDAO;
import org.folio.rest.jaxrs.model.Budget;
import org.folio.rest.jaxrs.model.BudgetAuditEvent;
import org.folio.rest.jaxrs.model.Fund;
import org.folio.rest.jaxrs.model.FundAuditEvent;
import org.folio.rest.jaxrs.model.OutboxEventLog;
import org.folio.rest.jaxrs.model.OutboxEventLog.EntityType;
import org.folio.rest.persist.DBConn;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.vertx.core.Future;
import io.vertx.core.json.Json;

@ExtendWith(MockitoExtension.class)
@CopilotGenerated(model = "Claude Opus 5")
public class AuditOutboxServiceTest {

  private static final String UNIT_ID = "1895e539-8dac-441e-b1f5-aab62b3fde60";

  @Mock
  private AuditOutboxEventLogDAO outboxEventLogDAO;
  @Mock
  private AuditEventProducer producer;
  @Mock
  private DBConn conn;
  @InjectMocks
  private AuditOutboxService auditOutboxService;

  @Captor
  private ArgumentCaptor<OutboxEventLog> eventLogCaptor;

  @Test
  void shouldSaveFundCreateOutboxLogWithoutOriginal() {
    var fund = fund();
    givenEventLogsAreSaved();

    auditOutboxService.saveFundOutboxLog(conn, fund, FundAuditEvent.Action.CREATE);

    var eventLog = savedEventLog();
    assertNotNull(eventLog.getEventId());
    assertEquals(EntityType.FUND, eventLog.getEntityType());
    assertEquals(FundAuditEvent.Action.CREATE.value(), eventLog.getAction());
    var payload = decode(eventLog, Fund.class);
    assertEquals(fund.getId(), payload.getEntity().getId());
    assertNull(payload.getOriginalEntity());
  }

  @Test
  void shouldSaveFundEditOutboxLogWithOriginal() {
    var original = fund();
    var fund = copy(original).withFundStatus(Fund.FundStatus.FROZEN);
    givenEventLogsAreSaved();

    auditOutboxService.saveFundOutboxLog(conn, fund, original, FundAuditEvent.Action.EDIT);

    var eventLog = savedEventLog();
    assertEquals(FundAuditEvent.Action.EDIT.value(), eventLog.getAction());
    var payload = decode(eventLog, Fund.class);
    assertEquals(Fund.FundStatus.FROZEN, payload.getEntity().getFundStatus());
    assertEquals(Fund.FundStatus.ACTIVE, payload.getOriginalEntity().getFundStatus());
  }

  @Test
  void shouldSaveBudgetEditOutboxLogWithOriginalAndFund() {
    var original = budget();
    var budget = copy(original).withBudgetStatus(Budget.BudgetStatus.FROZEN);
    var fund = fund().withId(budget.getFundId()).withAcqUnitIds(List.of(UNIT_ID));
    givenEventLogsAreSaved();

    auditOutboxService.saveBudgetOutboxLog(conn, budget, original, fund, BudgetAuditEvent.Action.EDIT);

    var eventLog = savedEventLog();
    assertEquals(EntityType.BUDGET, eventLog.getEntityType());
    assertEquals(BudgetAuditEvent.Action.EDIT.value(), eventLog.getAction());
    var payload = decodeBudget(eventLog);
    assertEquals(Budget.BudgetStatus.FROZEN, payload.getEntity().getBudgetStatus());
    assertEquals(Budget.BudgetStatus.ACTIVE, payload.getOriginalEntity().getBudgetStatus());
    assertEquals(fund.getId(), payload.getParentEntity().getId());
    assertEquals(List.of(UNIT_ID), payload.getParentEntity().getAcqUnitIds());
  }

  @Test
  void shouldSaveBudgetCreateOutboxLogWithFundAndWithoutOriginal() {
    var budget = budget();
    var fund = fund().withId(budget.getFundId());
    givenEventLogsAreSaved();

    auditOutboxService.saveBudgetOutboxLog(conn, budget, fund, BudgetAuditEvent.Action.CREATE);

    var payload = decodeBudget(savedEventLog());
    assertNull(payload.getOriginalEntity());
    assertEquals(fund.getId(), payload.getParentEntity().getId());
  }

  @Test
  void shouldSaveBudgetOutboxLogsInBatchWithMatchingOriginalsAndFunds() {
    var changedOriginal = budget();
    var changed = copy(changedOriginal).withBudgetStatus(Budget.BudgetStatus.FROZEN);
    var withoutOriginal = budget();
    var withoutFund = budget();
    var unrelatedOriginal = budget();
    var changedFund = fund().withId(changed.getFundId());
    var withoutOriginalFund = fund().withId(withoutOriginal.getFundId());
    var unrelatedFund = fund();
    givenEventLogsAreSaved();

    var result = auditOutboxService.saveBudgetOutboxLogs(conn, List.of(changed, withoutOriginal, withoutFund),
      List.of(unrelatedOriginal, changedOriginal), List.of(changedFund, withoutOriginalFund, unrelatedFund),
      BudgetAuditEvent.Action.EDIT);

    assertTrue(result.succeeded());
    var payloads = savedBudgetPayloadsById(3);
    assertEquals(Budget.BudgetStatus.FROZEN, payloads.get(changed.getId()).getEntity().getBudgetStatus());
    assertEquals(Budget.BudgetStatus.ACTIVE, payloads.get(changed.getId()).getOriginalEntity().getBudgetStatus());
    assertNull(payloads.get(withoutOriginal.getId()).getOriginalEntity());
    assertEquals(changedFund.getId(), payloads.get(changed.getId()).getParentEntity().getId());
    assertEquals(withoutOriginalFund.getId(), payloads.get(withoutOriginal.getId()).getParentEntity().getId());
    assertNull(payloads.get(withoutFund.getId()).getParentEntity());
  }

  @Test
  void shouldSendBudgetEventWithFundFromOutboxPayload() {
    var budget = budget();
    var fund = fund().withId(budget.getFundId()).withAcqUnitIds(List.of(UNIT_ID));
    var eventLog = eventLog(EntityType.BUDGET, BudgetAuditEvent.Action.CREATE.value(),
      Json.encode(AuditEntityWrapper.of(budget, null, fund)));
    when(producer.sendBudgetEvent(any(), any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());

    var results = auditOutboxService.sendEventLogsToKafka(List.of(eventLog), Map.of());

    assertTrue(results.stream().allMatch(Future::succeeded));
    verify(producer).sendBudgetEvent(eq(eventLog.getEventId()), argThat(sent -> budget.getId().equals(sent.getId())), isNull(),
      argThat(sentFund -> fund.getId().equals(sentFund.getId()) && List.of(UNIT_ID).equals(sentFund.getAcqUnitIds())),
      eq(BudgetAuditEvent.Action.CREATE), any());
  }

  @Test
  void shouldSendBudgetEventWithoutFundForOutboxPayloadWrittenWithoutFund() {
    // Verifies sending of event for a budget event log that was written without fund snapshot (legacy event log)
    var budget = budget();
    var legacyPayload = "{\"entity\":" + Json.encode(budget) + ",\"originalEntity\": null}";
    var eventLog = eventLog(EntityType.BUDGET, BudgetAuditEvent.Action.EDIT.value(), legacyPayload);
    when(producer.sendBudgetEvent(any(), any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());

    var results = auditOutboxService.sendEventLogsToKafka(List.of(eventLog), Map.of());

    assertTrue(results.stream().allMatch(Future::succeeded));
    verify(producer).sendBudgetEvent(eq(eventLog.getEventId()), argThat(sent -> budget.getId().equals(sent.getId())), isNull(),
      isNull(), eq(BudgetAuditEvent.Action.EDIT), any());
  }

  @Test
  void shouldSendEventWithIdOfItsOutboxLogOnEveryAttempt() {
    var fundLog = eventLog(EntityType.FUND, FundAuditEvent.Action.EDIT.value(), Json.encode(AuditEntityWrapper.of(fund(), fund())));
    var budgetLog = eventLog(EntityType.BUDGET, BudgetAuditEvent.Action.EDIT.value(),
      Json.encode(AuditEntityWrapper.of(budget(), budget(), fund())));
    when(producer.sendFundEvent(any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());
    when(producer.sendBudgetEvent(any(), any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());

    auditOutboxService.sendEventLogsToKafka(List.of(fundLog, budgetLog), Map.of());
    auditOutboxService.sendEventLogsToKafka(List.of(fundLog, budgetLog), Map.of());

    verify(producer, times(2)).sendFundEvent(eq(fundLog.getEventId()), any(), any(), any(), any());
    verify(producer, times(2)).sendBudgetEvent(eq(budgetLog.getEventId()), any(), any(), any(), any(), any());
    verifyNoMoreInteractions(producer);
  }

  @Test
  void shouldSkipBrokenEventLogsAndSendValidOnes() {
    var validPayload = Json.encode(AuditEntityWrapper.of(fund(), null));
    var eventLogs = List.of(
      eventLog(EntityType.FUND, "Unknown action", validPayload),
      eventLog(EntityType.BUDGET, BudgetAuditEvent.Action.EDIT.value(), "not a json"),
      eventLog(EntityType.BUDGET, BudgetAuditEvent.Action.EDIT.value(), "{}"), // no entity in the payload
      eventLog(null, FundAuditEvent.Action.CREATE.value(), validPayload),
      eventLog(EntityType.FUND, FundAuditEvent.Action.CREATE.value(), validPayload)); // the only valid one
    when(producer.sendFundEvent(any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());

    var results = auditOutboxService.sendEventLogsToKafka(eventLogs, Map.of());

    // broken logs complete successfully, so they are deleted together with the sent ones
    assertTrue(results.stream().allMatch(Future::succeeded));
    verify(producer).sendFundEvent(any(), any(), any(), eq(FundAuditEvent.Action.CREATE), any());
    verifyNoMoreInteractions(producer);
  }

  private void givenEventLogsAreSaved() {
    when(outboxEventLogDAO.saveEventLog(any(), any())).thenReturn(Future.succeededFuture());
  }

  private OutboxEventLog savedEventLog() {
    verify(outboxEventLogDAO).saveEventLog(eq(conn), eventLogCaptor.capture());
    return eventLogCaptor.getValue();
  }

  private Map<String, AuditEntityWrapper<Budget, Fund>> savedBudgetPayloadsById(int expectedCount) {
    verify(outboxEventLogDAO, times(expectedCount)).saveEventLog(eq(conn), eventLogCaptor.capture());
    return eventLogCaptor.getAllValues().stream()
      .map(this::decodeBudget)
      .collect(Collectors.toMap(payload -> payload.getEntity().getId(), Function.identity()));
  }

  private <T> AuditEntityWrapper<T, Void> decode(OutboxEventLog eventLog, Class<T> entityClass) {
    return auditOutboxService.decodePayload(eventLog.getPayload(), entityClass, Void.class);
  }

  private AuditEntityWrapper<Budget, Fund> decodeBudget(OutboxEventLog eventLog) {
    return auditOutboxService.decodePayload(eventLog.getPayload(), Budget.class, Fund.class);
  }

  private OutboxEventLog eventLog(EntityType entityType, String action, String payload) {
    return new OutboxEventLog()
      .withEventId(UUID.randomUUID().toString())
      .withEntityType(entityType)
      .withAction(action)
      .withPayload(payload);
  }

  @SuppressWarnings("unchecked")
  private <T> T copy(T entity) {
    return (T) Json.decodeValue(Json.encode(entity), entity.getClass());
  }

  private Budget budget() {
    return new Budget()
      .withId(UUID.randomUUID().toString())
      .withName("History FY2026")
      .withBudgetStatus(Budget.BudgetStatus.ACTIVE)
      .withFundId(UUID.randomUUID().toString())
      .withFiscalYearId(UUID.randomUUID().toString());
  }

  private Fund fund() {
    return new Fund()
      .withId(UUID.randomUUID().toString())
      .withCode("HIST")
      .withName("History")
      .withFundStatus(Fund.FundStatus.ACTIVE);
  }

}
