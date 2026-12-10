package org.folio.service.budget;

import io.vertx.core.Future;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.folio.dao.budget.BudgetDAO;
import org.folio.dao.budget.BudgetPostgresDAO;
import org.folio.rest.core.model.RequestContext;
import org.folio.rest.jaxrs.model.Budget;
import org.folio.rest.jaxrs.model.BudgetAuditEvent;
import org.folio.rest.jaxrs.model.Fund;
import org.folio.rest.persist.DBClient;
import org.folio.rest.persist.DBClientFactory;
import org.folio.rest.persist.DBConn;
import org.folio.service.audit.AuditOutboxService;
import org.folio.service.fund.FundService;
import org.folio.service.group.GroupService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import static io.vertx.core.Future.failedFuture;
import static io.vertx.core.Future.succeededFuture;
import static org.folio.rest.impl.BudgetAPI.BUDGET_TABLE;
import static org.folio.service.ServiceTestUtils.createRowSet;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(VertxExtension.class)
public class BudgetServiceTest {
  private AutoCloseable mockitoMocks;
  private BudgetService budgetService;

  @Mock
  private DBClientFactory dbClientFactory;
  @Mock
  private GroupService groupService;
  @Mock
  private AuditOutboxService auditOutboxService;
  @Mock
  private FundService fundService;
  @Mock
  private BudgetDAO mockedBudgetDAO;
  @Mock
  private RequestContext requestContext;
  @Mock
  private DBClient dbClient;
  @Mock
  private DBConn conn;
  @Captor
  private ArgumentCaptor<String> tableNameCaptor;
  @Captor
  protected ArgumentCaptor<List<Budget>> budgetListCaptor;
  @Captor
  protected ArgumentCaptor<Budget> budgetCaptor;


  @BeforeEach
  public void init() {
    mockitoMocks = MockitoAnnotations.openMocks(this);
    BudgetDAO budgetDAO = new BudgetPostgresDAO();
    budgetService = new BudgetService(dbClientFactory, budgetDAO, groupService, auditOutboxService, fundService);
  }

  @AfterEach
  public void afterEach() throws Exception {
    mockitoMocks.close();
  }

  @Test
  void testCreateBudgetSavesOutboxLogWithFund(VertxTestContext testContext) {
    var fund = new Fund().withId(UUID.randomUUID().toString()).withAcqUnitIds(List.of("unit1"));
    var budget = new Budget().withId(UUID.randomUUID().toString()).withFundId(fund.getId());
    var service = new BudgetService(dbClientFactory, mockedBudgetDAO, groupService, auditOutboxService, fundService);
    givenTransaction();
    doReturn(succeededFuture(budget)).when(mockedBudgetDAO).createBudget(budget, conn);
    doReturn(succeededFuture()).when(groupService).updateBudgetIdForGroupFundFiscalYears(budget, conn);
    doReturn(succeededFuture(fund)).when(fundService).getFundById(fund.getId(), conn);
    doReturn(succeededFuture()).when(auditOutboxService)
      .saveBudgetOutboxLog(conn, budget, fund, BudgetAuditEvent.Action.CREATE);

    testContext.assertComplete(service.createBudget(budget, requestContext))
      .onComplete(event -> {
        testContext.verify(() -> verify(auditOutboxService)
          .saveBudgetOutboxLog(conn, budget, fund, BudgetAuditEvent.Action.CREATE));
        testContext.completeNow();
      });
  }

  @Test
  void testUpdateBudgetSavesOutboxLogWithFund(VertxTestContext testContext) {
    var fund = new Fund().withId(UUID.randomUUID().toString()).withAcqUnitIds(List.of("unit1"));
    var original = new Budget().withId(UUID.randomUUID().toString()).withFundId(fund.getId());
    var budget = new Budget().withId(original.getId()).withFundId(fund.getId()).withAllowableEncumbrance(50.0);
    var service = new BudgetService(dbClientFactory, mockedBudgetDAO, groupService, auditOutboxService, fundService);
    givenTransaction();
    doReturn(succeededFuture(original)).when(mockedBudgetDAO).getBudgetById(budget.getId(), conn);
    doReturn(succeededFuture()).when(mockedBudgetDAO).updateBudget(budget, conn);
    doReturn(succeededFuture(fund)).when(fundService).getFundById(fund.getId(), conn);
    doReturn(succeededFuture()).when(auditOutboxService)
      .saveBudgetOutboxLog(conn, budget, original, fund, BudgetAuditEvent.Action.EDIT);

    testContext.assertComplete(service.updateBudget(budget, requestContext))
      .onComplete(event -> {
        testContext.verify(() -> verify(auditOutboxService)
          .saveBudgetOutboxLog(conn, budget, original, fund, BudgetAuditEvent.Action.EDIT));
        testContext.completeNow();
      });
  }

  @Test
  void testUpdateBudgetDoesNotSaveOutboxLogWhenUpdateFails(VertxTestContext testContext) {
    var budget = new Budget().withId(UUID.randomUUID().toString()).withFundId(UUID.randomUUID().toString());
    var service = new BudgetService(dbClientFactory, mockedBudgetDAO, groupService, auditOutboxService, fundService);
    givenTransaction();
    doReturn(succeededFuture(budget)).when(mockedBudgetDAO).getBudgetById(budget.getId(), conn);
    doReturn(failedFuture(new IllegalStateException("update failed"))).when(mockedBudgetDAO).updateBudget(budget, conn);

    service.updateBudget(budget, requestContext)
      .onComplete(testContext.failing(error -> {
        testContext.verify(() -> {
          verify(fundService, never()).getFundById(any(), any());
          verify(auditOutboxService, never()).saveBudgetOutboxLog(any(), any(), any(), any(), any());
          verify(auditOutboxService, never()).processOutboxEventLogs(any(), any());
        });
        testContext.completeNow();
      }));
  }

  @Test
  void testCreateBatchBudgets(VertxTestContext testContext) {
    Budget budget1 = new Budget()
      .withId(UUID.randomUUID().toString());
    Budget budget2 = new Budget()
      .withId(UUID.randomUUID().toString());
    List<Budget> budgets = List.of(budget1, budget2);
    doAnswer(invocation -> succeededFuture(createRowSet(invocation.getArgument(1))))
      .when(conn).saveBatch(eq(BUDGET_TABLE), anyList());
    doReturn(succeededFuture(null))
      .when(groupService).updateBudgetIdForGroupFundFiscalYears(any(Budget.class), eq(conn));
    testContext.assertComplete(budgetService.createBatchBudgets(budgets, conn))
      .onComplete(event -> {
        testContext.verify(() -> {
          verify(conn, times(1)).saveBatch(tableNameCaptor.capture(), budgetListCaptor.capture());
          verify(groupService, times(2)).updateBudgetIdForGroupFundFiscalYears(
            budgetCaptor.capture(), eq(conn));
          List<String> savedTableNames = tableNameCaptor.getAllValues();
          List<List<Budget>> savedBudgetLists = budgetListCaptor.getAllValues();
          assertEquals(BUDGET_TABLE, savedTableNames.getFirst());
          List<Budget> savedBudgets = savedBudgetLists.getFirst();
          assertEquals(2, savedBudgets.size());
          assertEquals(budget1.getId(), savedBudgets.get(0).getId());
          assertEquals(budget2.getId(), savedBudgets.get(1).getId());
          List<Budget> savedBudgetsForGffy = budgetCaptor.getAllValues();
          assertEquals(2, savedBudgetsForGffy.size());
          assertEquals(budget1.getId(), savedBudgetsForGffy.get(0).getId());
          assertEquals(budget2.getId(), savedBudgetsForGffy.get(1).getId());
        });
        testContext.completeNow();
      });
  }

  private void givenTransaction() {
    doReturn(dbClient).when(dbClientFactory).getDbClient(requestContext);
    doAnswer(invocation -> {
      Function<DBConn, Future<?>> function = invocation.getArgument(0);
      return function.apply(conn);
    }).when(dbClient).withTrans(any());
  }

}
