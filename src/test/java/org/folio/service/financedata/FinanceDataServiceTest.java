package org.folio.service.financedata;

import static io.vertx.core.json.JsonObject.mapFrom;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import io.vertx.core.Future;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.folio.rest.core.model.RequestContext;
import org.folio.rest.jaxrs.model.Batch;
import org.folio.rest.jaxrs.model.Budget;
import org.folio.rest.jaxrs.model.BudgetAuditEvent;
import org.folio.rest.jaxrs.model.FiscalYear;
import org.folio.rest.jaxrs.model.Fund;
import org.folio.rest.jaxrs.model.FundAuditEvent;
import org.folio.rest.jaxrs.model.FundTags;
import org.folio.rest.jaxrs.model.FyFinanceData;
import org.folio.rest.jaxrs.model.FyFinanceDataCollection;
import org.folio.rest.jaxrs.model.Transaction;
import org.folio.rest.persist.DBClient;
import org.folio.rest.persist.DBConn;
import org.folio.service.audit.AuditOutboxService;
import org.folio.service.budget.BudgetService;
import org.folio.service.fiscalyear.FiscalYearService;
import org.folio.service.fund.FundService;
import org.folio.service.transactions.batch.BatchTransactionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatcher;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

@ExtendWith(VertxExtension.class)
public class FinanceDataServiceTest {

  @Mock
  private FundService fundService;
  @Mock
  private BudgetService budgetService;
  @Mock
  private RequestContext requestContext;
  @Mock
  private FiscalYearService fiscalYearService;
  @Mock
  private BatchTransactionService batchTransactionService;
  @Mock
  private DBClient dbClient;
  @Mock
  private DBConn dbConn;
  @Mock
  private AuditOutboxService auditOutboxService;

  @InjectMocks
  private FinanceDataService financeDataService;

  private AutoCloseable mockitoMocks;

  @BeforeEach
  void setUp() {
    mockitoMocks = MockitoAnnotations.openMocks(this);
    when(auditOutboxService.saveFundOutboxLogs(any(), any(), any(), any())).thenReturn(Future.succeededFuture());
    when(auditOutboxService.saveBudgetOutboxLogs(any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());
  }

  @AfterEach
  void tearDown() throws Exception {
    mockitoMocks.close();
  }

  @Test
  void shouldSuccessfullyUpdateFinanceData(VertxTestContext testContext) {
    var collection = createTestFinanceDataCollection();
    var oldFund = new Fund().withId(collection.getFyFinanceData().getFirst().getFundId())
      .withName("NAME").withCode("CODE").withFundStatus(Fund.FundStatus.ACTIVE)
      .withDescription("Old des");
    var oldBudget = new Budget().withId(collection.getFyFinanceData().getFirst().getBudgetId())
      .withName("NAME")
      .withBudgetStatus(Budget.BudgetStatus.ACTIVE);
    var fiscalYear = new FiscalYear()
      .withPeriodStart(Date.from(Instant.now().minus(100, ChronoUnit.DAYS)))
      .withPeriodEnd(Date.from(Instant.now().plus(100, ChronoUnit.DAYS)))
      .withCurrency("USD");
    setupMocks(oldFund, oldBudget, fiscalYear);

    testContext.assertComplete(financeDataService.update(collection, requestContext)
      .onComplete(testContext.succeeding(result -> {
        testContext.verify(() -> {
          verifyFundUpdates(collection);
          verifyBudgetUpdates(collection);
          verifyAllocationCreation(collection);
        });
        testContext.completeNow();
      })));
  }

  @Test
  void shouldFailUpdateWhenFundServiceFails(VertxTestContext testContext) {
    var collection = createTestFinanceDataCollection();
    var expectedError = new RuntimeException("Fund service error");
    var fiscalYear = new FiscalYear()
      .withPeriodStart(Date.from(Instant.now().minus(100, ChronoUnit.DAYS)))
      .withPeriodEnd(Date.from(Instant.now().plus(100, ChronoUnit.DAYS)))
      .withCurrency("USD");

    setupMocksForFailure(expectedError, fiscalYear);

    financeDataService.update(collection, requestContext)
      .onComplete(testContext.failing(error -> {
        testContext.verify(() -> {
          assertEquals("Failed to update funds", error.getMessage());
          verify(budgetService, never()).updateBatchBudgets(any(), any(), anyBoolean());
          verify(fundService, never()).updateFunds(any(), any());
        });
        testContext.completeNow();
      }));
  }

  @Test
  void negative_testCreateAllocationTransactionUsingReflection() throws Exception {
    var data = new FyFinanceData()
      .withFundId(UUID.randomUUID().toString())
      .withBudgetId(UUID.randomUUID().toString())
      .withBudgetAllocationChange(50.0)
      .withFiscalYearId(UUID.randomUUID().toString());
    var fiscalYear = new FiscalYear().withCurrency("USD");

    // Use reflection to access the private method
    var method = FinanceDataService.class.getDeclaredMethod("createAllocationTransaction", FyFinanceData.class, String.class);
    method.setAccessible(true);

    Transaction transaction = (Transaction) method.invoke(financeDataService, data, fiscalYear.getCurrency());
    assertEquals(Transaction.TransactionType.ALLOCATION, transaction.getTransactionType());
    assertEquals(data.getFundId(), transaction.getToFundId());
    assertEquals(fiscalYear.getCurrency(), transaction.getCurrency());
    assertEquals(50.0, transaction.getAmount());
  }

  @Test
  void shouldUpdateFundAndBudgetWhenCollectionContainsNullBudgetId(VertxTestContext testContext) {
    String fiscalYearId = UUID.randomUUID().toString();
    String fundId1 = UUID.randomUUID().toString();
    String fundId2 = UUID.randomUUID().toString();
    String budgetId1 = UUID.randomUUID().toString();

    // Entry with existing budgetId
    FyFinanceData dataWithBudget = new FyFinanceData()
      .withFiscalYearId(fiscalYearId)
      .withFundId(fundId1)
      .withBudgetId(budgetId1)
      .withFundStatus("Inactive")
      .withFundDescription("Updated Desc")
      .withBudgetStatus("Inactive")
      .withBudgetAllowableExpenditure(90.0)
      .withBudgetAllowableEncumbrance(80.0);
    // Entry with null budgetId - should not cause NPE with Objects.equals in setNewValues
    FyFinanceData dataWithNullBudgetId = new FyFinanceData()
      .withFiscalYearId(fiscalYearId)
      .withFundId(fundId2)
      .withFundStatus("Active")
      .withBudgetStatus("Active")
      .withBudgetAllocationChange(1.0);

    var collection = new FyFinanceDataCollection()
      .withFyFinanceData(List.of(dataWithBudget, dataWithNullBudgetId));
    var fund1 = new Fund().withId(fundId1).withFundStatus(Fund.FundStatus.ACTIVE).withDescription("Old");
    var fund2 = new Fund().withId(fundId2).withFundStatus(Fund.FundStatus.ACTIVE);
    var budget1 = new Budget().withId(budgetId1).withBudgetStatus(Budget.BudgetStatus.ACTIVE);
    var fiscalYear = new FiscalYear()
      .withPeriodStart(Date.from(Instant.now().minus(100, ChronoUnit.DAYS)))
      .withPeriodEnd(Date.from(Instant.now().plus(100, ChronoUnit.DAYS)))
      .withCurrency("USD");

    List<Budget> createdBudgets = new ArrayList<>();
    when(requestContext.toDBClient()).thenReturn(dbClient);
    when(dbClient.withTrans(any())).thenAnswer(invocation -> {
      Function<DBConn, Future<Void>> function = invocation.getArgument(0);
      return function.apply(dbConn);
    });
    when(fiscalYearService.getFiscalYearById(anyString(), any(DBConn.class)))
      .thenReturn(Future.succeededFuture(fiscalYear));
    when(fundService.getFundsByIds(any(), any(DBConn.class)))
      .thenReturn(Future.succeededFuture(List.of(fund1, fund2)));
    when(fundService.updateFunds(any(), any(DBConn.class)))
      .thenReturn(Future.succeededFuture());
    when(budgetService.createBatchBudgets(anyList(), any(DBConn.class)))
      .thenAnswer(invocation -> {
        List<Budget> budgets = invocation.getArgument(0);
        createdBudgets.addAll(budgets.stream().map(b -> mapFrom(b).mapTo(Budget.class)).toList());
        return Future.succeededFuture();
      });
    when(budgetService.getBudgetsByIds(any(), any(DBConn.class)))
      .thenAnswer(invocation -> {
        List<String> ids = invocation.getArgument(0);
        List<Budget> result = new ArrayList<>();
        if (ids.contains(budgetId1)) result.add(budget1);
        result.addAll(createdBudgets.stream().filter(b -> ids.contains(b.getId())).toList());
        return Future.succeededFuture(result);
      });
    when(budgetService.updateBatchBudgets(any(), any(DBConn.class), anyBoolean()))
      .thenReturn(Future.succeededFuture());
    when(batchTransactionService.processBatch(any(Batch.class), any(DBConn.class), anyMap()))
      .thenReturn(Future.succeededFuture());

    testContext.assertComplete(financeDataService.update(collection, requestContext)
      .onComplete(testContext.succeeding(result -> {
        testContext.verify(() -> {
          ArgumentCaptor<List<Fund>> fundCaptor = ArgumentCaptor.forClass(List.class);
          verify(fundService).updateFunds(fundCaptor.capture(), eq(dbConn));
          // fund2 has no changes, so it is not saved and its metadata is kept
          assertEquals(List.of(fundId1), fundCaptor.getValue().stream().map(Fund::getId).toList());
          Fund updatedFund1 = fundCaptor.getValue().get(0);
          assertEquals(Fund.FundStatus.INACTIVE, updatedFund1.getFundStatus());
          assertEquals("Updated Desc", updatedFund1.getDescription());

          ArgumentCaptor<List<Budget>> budgetCaptor = ArgumentCaptor.forClass(List.class);
          verify(budgetService).updateBatchBudgets(budgetCaptor.capture(), eq(dbConn), anyBoolean());
          Budget updatedBudget1 = budgetCaptor.getValue().stream()
            .filter(b -> b.getId().equals(budgetId1)).findFirst().orElseThrow();
          assertEquals(Budget.BudgetStatus.INACTIVE, updatedBudget1.getBudgetStatus());
          assertEquals(90.0, updatedBudget1.getAllowableExpenditure());
          assertEquals(80.0, updatedBudget1.getAllowableEncumbrance());

          // one audit log per changed fund: fund2 has no changes
          verify(auditOutboxService).saveFundOutboxLogs(eq(dbConn), argThat(withIds(Fund::getId, fundId1)), any(),
            eq(FundAuditEvent.Action.EDIT));
          // one audit log per budget for the whole operation: Create for the new budget, Edit for the existing one
          var newBudgetId = dataWithNullBudgetId.getBudgetId();
          verify(auditOutboxService).saveBudgetOutboxLogs(eq(dbConn), argThat(withIds(Budget::getId, newBudgetId)),
            eq(List.of()), argThat(withIds(Fund::getId, fundId1, fundId2)), eq(BudgetAuditEvent.Action.CREATE));
          verify(auditOutboxService).saveBudgetOutboxLogs(eq(dbConn), argThat(withIds(Budget::getId, budgetId1)), any(),
            argThat(withIds(Fund::getId, fundId1, fundId2)), eq(BudgetAuditEvent.Action.EDIT));
          // the budget audit logs get the funds as changed by the same request
          ArgumentCaptor<List<Fund>> auditFundsCaptor = ArgumentCaptor.forClass(List.class);
          verify(auditOutboxService).saveBudgetOutboxLogs(eq(dbConn), any(), any(), auditFundsCaptor.capture(),
            eq(BudgetAuditEvent.Action.EDIT));
          var auditFund1 = auditFundsCaptor.getValue().stream().filter(f -> fundId1.equals(f.getId())).findFirst().orElseThrow();
          assertEquals(Fund.FundStatus.INACTIVE, auditFund1.getFundStatus());
          assertEquals("Updated Desc", auditFund1.getDescription());
        });
        testContext.completeNow();
      })));
  }

  @Test
  void shouldCreateNewBudgetAndAllocation(VertxTestContext testContext) {
    String fiscalYearId = UUID.randomUUID().toString();
    String fundId = UUID.randomUUID().toString();
    FyFinanceData financeData = new FyFinanceData()
      .withFiscalYearId(fiscalYearId)
      .withFundId(fundId)
      .withFundCode("CODE CHANGED")
      .withFundName("NAME")
      .withFundStatus("Inactive")
      .withFundDescription("New Description")
      .withFundAcqUnitIds(List.of("unit1"))
      .withBudgetName("NAME")
      .withBudgetStatus("Inactive")
      .withBudgetAllocationChange(1.0)
      .withBudgetAllowableExpenditure(800.0)
      .withBudgetAllowableEncumbrance(700.0)
      .withBudgetAcqUnitIds(List.of("unit1"));
    var collection = new FyFinanceDataCollection()
      .withFyFinanceData(List.of(financeData));
    var oldFund = new Fund().withId(collection.getFyFinanceData().getFirst().getFundId())
      .withName("NAME").withCode("CODE").withFundStatus(Fund.FundStatus.ACTIVE)
      .withDescription("Old des");
    var newBudget = new Budget().withId(UUID.randomUUID().toString())
      .withName("NAME")
      .withBudgetStatus(Budget.BudgetStatus.ACTIVE);
    var fiscalYear = new FiscalYear()
      .withPeriodStart(Date.from(Instant.now().minus(100, ChronoUnit.DAYS)))
      .withPeriodEnd(Date.from(Instant.now().plus(100, ChronoUnit.DAYS)))
      .withCurrency("USD");
    setupMocks(oldFund, newBudget, fiscalYear);

    testContext.assertComplete(financeDataService.update(collection, requestContext)
      .onComplete(testContext.succeeding(result -> {
        testContext.verify(() -> {
          verifyFundUpdates(collection);
          verifyBudgetCreation();
          verifyBudgetUpdates(collection);
          verifyAllocationCreation(collection);
        });
        testContext.completeNow();
      })));
  }

  private void setupMocks(Fund oldFund, Budget oldBudget, FiscalYear fiscalYear) {
    List<Budget> createdBudgets = new ArrayList<>();
    when(requestContext.toDBClient()).thenReturn(dbClient);
    when(dbClient.withTrans(any()))
      .thenAnswer(invocation -> {
        Function<DBConn, Future<Void>> function = invocation.getArgument(0);
        return function.apply(dbConn);
      });
    when(fundService.getFundsByIds(any(), any(DBConn.class)))
      .thenReturn(Future.succeededFuture(List.of(oldFund)));
    when(fundService.updateFunds(any(), any(DBConn.class)))
      .thenReturn(Future.succeededFuture());
    when(budgetService.getBudgetsByIds(any(), any(DBConn.class)))
      .thenAnswer(invocation -> {
        if (createdBudgets.isEmpty()) {
          return Future.succeededFuture(List.of(oldBudget));
        } else {
          return Future.succeededFuture(createdBudgets);
        }
      });
    when(budgetService.updateBatchBudgets(any(), any(DBConn.class), anyBoolean()))
      .thenReturn(Future.succeededFuture());
    when(budgetService.createBatchBudgets(any(), any(DBConn.class)))
      .thenReturn(Future.succeededFuture());
    when(budgetService.createBatchBudgets(anyList(), any(DBConn.class)))
      .thenAnswer(invocation -> {
        List<Budget> budgets = invocation.getArgument(0);
        createdBudgets.addAll(budgets.stream().map(b -> mapFrom(b).mapTo(Budget.class)).toList());
        return Future.succeededFuture();
      });
    when(batchTransactionService.processBatch(any(Batch.class), any(DBConn.class), anyMap()))
      .thenReturn(Future.succeededFuture());
    when(fiscalYearService.getFiscalYearById(anyString(), any(DBConn.class)))
      .thenReturn(Future.succeededFuture(fiscalYear));
  }

  private static <T> ArgumentMatcher<List<T>> withIds(Function<T, String> idGetter, String... ids) {
    return entities -> entities.stream().map(idGetter).toList().equals(List.of(ids));
  }

  private void setupMocksForFailure(RuntimeException expectedError, FiscalYear fiscalYear) {
    when(requestContext.toDBClient()).thenReturn(dbClient);
    when(dbClient.withTrans(any()))
      .thenAnswer(invocation -> {
        Function<DBConn, Future<Void>> function = invocation.getArgument(0);
        return function.apply(dbConn);
      });

    when(fundService.getFundsByIds(any(), any())).thenReturn(Future.failedFuture(expectedError));
    when(budgetService.getBudgetsByIds(any(), any())).thenReturn(Future.succeededFuture());
    when(fiscalYearService.getFiscalYearById(anyString(), any(DBConn.class))).thenReturn(Future.succeededFuture(fiscalYear));
  }

  private void verifyFundUpdates(FyFinanceDataCollection collection) {
    ArgumentCaptor<List<String>> fundIdsCaptor = ArgumentCaptor.forClass(List.class);
    verify(fundService).getFundsByIds(fundIdsCaptor.capture(), eq(dbConn));
    assertEquals(collection.getFyFinanceData().getFirst().getFundId(), fundIdsCaptor.getValue().getFirst());

    ArgumentCaptor<List<Fund>> fundCaptor = ArgumentCaptor.forClass(List.class);
    verify(fundService).updateFunds(fundCaptor.capture(), eq(dbConn));
    Fund updatedFund = fundCaptor.getValue().getFirst();

    assertNotEquals("CODE CHANGED", updatedFund.getCode());
    assertNotEquals("NAME CHANGED", updatedFund.getName());

    assertEquals(Fund.FundStatus.INACTIVE, updatedFund.getFundStatus());
    assertEquals("New Description", updatedFund.getDescription());
  }

  private void verifyBudgetCreation() {
    ArgumentCaptor<List<Budget>> budgetCaptor = ArgumentCaptor.forClass(List.class);
    verify(budgetService).createBatchBudgets(budgetCaptor.capture(), eq(dbConn));
    Budget createdBudget = budgetCaptor.getValue().getFirst();

    assertEquals("Active", createdBudget.getBudgetStatus().value());
    assertEquals(0.0, createdBudget.getAllocated());
    assertNull(createdBudget.getAllowableExpenditure());
    assertNull(createdBudget.getAllowableEncumbrance());
  }

  private void verifyBudgetUpdates(FyFinanceDataCollection collection) {
    ArgumentCaptor<List<String>> budgetIdsCaptor = ArgumentCaptor.forClass(List.class);
    // the budgets are read before the update and again after all the changes, for the audit
    verify(budgetService, times(2)).getBudgetsByIds(budgetIdsCaptor.capture(), eq(dbConn));
    assertEquals(collection.getFyFinanceData().getFirst().getBudgetId(), budgetIdsCaptor.getValue().getFirst());

    ArgumentCaptor<List<Budget>> budgetCaptor = ArgumentCaptor.forClass(List.class);
    verify(budgetService).updateBatchBudgets(budgetCaptor.capture(), eq(dbConn), anyBoolean());
    Budget updatedBudget = budgetCaptor.getValue().getFirst();

    assertNotEquals("NAME CHANGED", updatedBudget.getName());
    assertNotEquals(1000.0, updatedBudget.getInitialAllocation());

    assertEquals("Inactive", updatedBudget.getBudgetStatus().value());
    assertEquals(800.0, updatedBudget.getAllowableExpenditure());
    assertEquals(700.0, updatedBudget.getAllowableEncumbrance());
  }

  private void verifyAllocationCreation(FyFinanceDataCollection collection) {
    ArgumentCaptor<Batch> batchCaptor = ArgumentCaptor.forClass(Batch.class);
    verify(batchTransactionService).processBatch(batchCaptor.capture(), eq(dbConn), anyMap());
    Batch batch = batchCaptor.getValue();

    assertEquals(1, batch.getTransactionsToCreate().size());
    Transaction tr = batch.getTransactionsToCreate().getFirst();
    assertEquals(Transaction.TransactionType.ALLOCATION, tr.getTransactionType());
    assertEquals(tr.getAmount(), collection.getFyFinanceData().getFirst().getBudgetAllocationChange());
  }

  private FyFinanceDataCollection createTestFinanceDataCollection() {
    String fiscalYearId = UUID.randomUUID().toString();
    String fundId = UUID.randomUUID().toString();
    String budgetId = UUID.randomUUID().toString();

    FyFinanceData financeData = new FyFinanceData()
      .withFiscalYearId(fiscalYearId)
      .withFundId(fundId)
      .withBudgetId(budgetId)
      .withFundCode("CODE CHANGED")
      .withFundName("NAME CHANGED")
      .withFundStatus("Inactive")
      .withFundDescription("New Description")
      .withFundAcqUnitIds(List.of("unit1"))
      .withFundTags(new FundTags().withTagList(List.of("Education")))
      .withBudgetName("NAME CHANGED")
      .withBudgetStatus("Inactive")
      .withBudgetInitialAllocation(1000.0)
      .withBudgetCurrentAllocation(5000.0)
      .withBudgetAllocationChange(1.0)
      .withBudgetAllowableExpenditure(800.0)
      .withBudgetAllowableEncumbrance(700.0)
      .withBudgetAcqUnitIds(List.of("unit1"));

    return new FyFinanceDataCollection()
      .withFyFinanceData(List.of(financeData));
  }

}
