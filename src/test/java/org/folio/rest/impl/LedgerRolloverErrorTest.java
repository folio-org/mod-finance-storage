package org.folio.rest.impl;

import static org.folio.rest.RestVerticle.OKAPI_HEADER_TENANT;
import static org.folio.rest.utils.TenantApiTestUtil.deleteTenant;
import static org.folio.rest.utils.TenantApiTestUtil.prepareTenant;
import static org.folio.rest.utils.TenantApiTestUtil.purge;
import static org.folio.rest.utils.TestEntities.BUDGET;
import static org.folio.rest.utils.TestEntities.FISCAL_YEAR;
import static org.folio.rest.utils.TestEntities.FUND;
import static org.folio.rest.utils.TestEntities.LEDGER;
import static org.folio.rest.utils.TestEntities.LEDGER_FISCAL_YEAR_ROLLOVER;
import static org.folio.rest.utils.TestEntities.LEDGER_FISCAL_YEAR_ROLLOVER_ERROR;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import org.folio.rest.jaxrs.model.Batch;
import org.folio.rest.jaxrs.model.Budget;
import org.folio.rest.jaxrs.model.BudgetRollover;
import org.folio.rest.jaxrs.model.Encumbrance;
import org.folio.rest.jaxrs.model.EncumbranceRollover;
import org.folio.rest.jaxrs.model.FiscalYear;
import org.folio.rest.jaxrs.model.Fund;
import org.folio.rest.jaxrs.model.Ledger;
import org.folio.rest.jaxrs.model.LedgerFiscalYearRollover;
import org.folio.rest.jaxrs.model.LedgerFiscalYearRolloverError;
import org.folio.rest.jaxrs.model.LedgerFiscalYearRolloverErrorCollection;
import org.folio.rest.jaxrs.model.TenantJob;
import org.folio.rest.jaxrs.model.Transaction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.restassured.http.Header;

/**
 * Runs the budget_encumbrances_rollover database function and checks the rollover errors it creates.
 */
public class LedgerRolloverErrorTest extends TestBase {

  private static final Header ROLLOVER_ERROR_TENANT_HEADER = new Header(OKAPI_HEADER_TENANT, "rollovererrortenant");
  private static final String BATCH_TRANSACTION_ENDPOINT = "/finance-storage/transactions/batch-all-or-nothing";
  private static final double ENCUMBRANCE_AMOUNT = 300d;
  private static TenantJob tenantJob;

  private String fromFiscalYearId;
  private String toFiscalYearId;
  private String ledgerId;

  @BeforeEach
  void prepareData() {
    tenantJob = prepareTenant(ROLLOVER_ERROR_TENANT_HEADER, false, false);
    fromFiscalYearId = createFiscalYear(2076);
    toFiscalYearId = createFiscalYear(2077);
    ledgerId = createLedger("LEDGER1");
  }

  @AfterEach
  void deleteData() {
    purge(ROLLOVER_ERROR_TENANT_HEADER);
  }

  @AfterAll
  static void after() {
    deleteTenant(tenantJob, ROLLOVER_ERROR_TENANT_HEADER);
  }

  @Test
  void testInsufficientFundsErrorContainsFundCode() {
    var fundId = createFundWithBudget("FUND1", ledgerId, Fund.FundStatus.ACTIVE);
    var encumbrance = createEncumbrance(UUID.randomUUID().toString(), fundId);

    // allocations are not rolled over, so there is no money for the encumbrance in the new fiscal year
    var error = rolloverAndGetSingleError(true);

    assertEquals("Insufficient funds", error.getErrorMessage());
    assertErrorDetails(error, encumbrance, "FUND1");
  }

  @Test
  void testBudgetNotFoundErrorContainsFundCode() {
    // budgets of inactive funds are not rolled over
    var fundId = createFundWithBudget("FUND1", ledgerId, Fund.FundStatus.INACTIVE);
    var encumbrance = createEncumbrance(UUID.randomUUID().toString(), fundId);

    var error = rolloverAndGetSingleError(false);

    assertEquals("Budget not found", error.getErrorMessage());
    assertErrorDetails(error, encumbrance, "FUND1");
  }

  @Test
  void testNotRolledOverLedgerErrorContainsFundCode() {
    var otherLedgerId = createLedger("LEDGER2");
    var fundId = createFundWithBudget("FUND1", ledgerId, Fund.FundStatus.ACTIVE);
    var otherFundId = createFundWithBudget("FUND2", otherLedgerId, Fund.FundStatus.ACTIVE);
    var orderId = UUID.randomUUID().toString();
    var encumbrance = createEncumbrance(orderId, fundId);
    createEncumbrance(orderId, otherFundId);

    var error = rolloverAndGetSingleError(false);

    assertThat(error.getErrorMessage(), startsWith("[WARNING] Part of the encumbrances belong to the ledger, which has not been rollovered"));
    assertErrorDetails(error, encumbrance, "FUND1");
  }

  private void assertErrorDetails(LedgerFiscalYearRolloverError error, Transaction encumbrance, String fundCode) {
    var details = error.getDetails().getAdditionalProperties();
    assertEquals(LedgerFiscalYearRolloverError.ErrorType.ORDER, error.getErrorType());
    assertEquals(encumbrance.getEncumbrance().getSourcePurchaseOrderId(), details.get("purchaseOrderId"));
    assertEquals(encumbrance.getEncumbrance().getSourcePoLineId(), details.get("poLineId"));
    assertEquals(ENCUMBRANCE_AMOUNT, ((Number) details.get("amount")).doubleValue());
    assertEquals(encumbrance.getFromFundId(), details.get("fundId"));
    assertEquals(fundCode, details.get("fundCode"));
  }

  private LedgerFiscalYearRolloverError rolloverAndGetSingleError(boolean restrictEncumbrance) {
    var rollover = new LedgerFiscalYearRollover()
      .withId(UUID.randomUUID().toString())
      .withLedgerId(ledgerId)
      .withFromFiscalYearId(fromFiscalYearId)
      .withToFiscalYearId(toFiscalYearId)
      .withRolloverType(LedgerFiscalYearRollover.RolloverType.PREVIEW)
      .withRestrictEncumbrance(restrictEncumbrance)
      .withBudgetsRollover(List.of(new BudgetRollover().withRolloverAllocation(false)))
      .withEncumbrancesRollover(List.of(new EncumbranceRollover()
        .withOrderType(EncumbranceRollover.OrderType.ONE_TIME)
        .withBasedOn(EncumbranceRollover.BasedOn.INITIAL_AMOUNT)));
    createEntity(LEDGER_FISCAL_YEAR_ROLLOVER.getEndpoint(), rollover, ROLLOVER_ERROR_TENANT_HEADER);

    var errors = getData(LEDGER_FISCAL_YEAR_ROLLOVER_ERROR.getEndpoint(), ROLLOVER_ERROR_TENANT_HEADER)
      .as(LedgerFiscalYearRolloverErrorCollection.class)
      .getLedgerFiscalYearRolloverErrors();
    assertEquals(1, errors.size());
    assertEquals(rollover.getId(), errors.getFirst().getLedgerRolloverId());
    return errors.getFirst();
  }

  private String createFiscalYear(int year) {
    var fiscalYear = new FiscalYear()
      .withId(UUID.randomUUID().toString())
      .withCode("FY" + year)
      .withName("Fiscal year " + year)
      .withSeries("FY")
      .withCurrency("USD")
      .withPeriodStart(Date.from(Instant.parse(year + "-01-01T00:00:00Z")))
      .withPeriodEnd(Date.from(Instant.parse(year + "-12-31T23:59:59Z")));
    createEntity(FISCAL_YEAR.getEndpoint(), fiscalYear, ROLLOVER_ERROR_TENANT_HEADER);
    return fiscalYear.getId();
  }

  private String createLedger(String code) {
    var ledger = new Ledger()
      .withId(UUID.randomUUID().toString())
      .withCode(code)
      .withName(code)
      .withFiscalYearOneId(fromFiscalYearId)
      .withLedgerStatus(Ledger.LedgerStatus.ACTIVE);
    createEntity(LEDGER.getEndpoint(), ledger, ROLLOVER_ERROR_TENANT_HEADER);
    return ledger.getId();
  }

  private String createFundWithBudget(String code, String fundLedgerId, Fund.FundStatus fundStatus) {
    var fund = new Fund()
      .withId(UUID.randomUUID().toString())
      .withCode(code)
      .withName(code)
      .withLedgerId(fundLedgerId)
      .withFundStatus(fundStatus);
    createEntity(FUND.getEndpoint(), fund, ROLLOVER_ERROR_TENANT_HEADER);

    var budget = new Budget()
      .withId(UUID.randomUUID().toString())
      .withName(code + "-FY2076")
      .withBudgetStatus(Budget.BudgetStatus.ACTIVE)
      .withFundId(fund.getId())
      .withFiscalYearId(fromFiscalYearId)
      .withInitialAllocation(1000d)
      .withAllowableEncumbrance(100d)
      .withAllowableExpenditure(100d);
    createEntity(BUDGET.getEndpoint(), budget, ROLLOVER_ERROR_TENANT_HEADER);
    return fund.getId();
  }

  private Transaction createEncumbrance(String orderId, String fundId) {
    var encumbrance = new Transaction()
      .withId(UUID.randomUUID().toString())
      .withTransactionType(Transaction.TransactionType.ENCUMBRANCE)
      .withSource(Transaction.Source.PO_LINE)
      .withCurrency("USD")
      .withAmount(ENCUMBRANCE_AMOUNT)
      .withFromFundId(fundId)
      .withFiscalYearId(fromFiscalYearId)
      .withEncumbrance(new Encumbrance()
        .withOrderType(Encumbrance.OrderType.ONE_TIME)
        .withOrderStatus(Encumbrance.OrderStatus.OPEN)
        .withStatus(Encumbrance.Status.UNRELEASED)
        .withSourcePurchaseOrderId(orderId)
        .withSourcePoLineId(UUID.randomUUID().toString())
        .withInitialAmountEncumbered(ENCUMBRANCE_AMOUNT)
        .withSubscription(false)
        .withReEncumber(true));
    postData(BATCH_TRANSACTION_ENDPOINT, valueAsString(new Batch().withTransactionsToCreate(List.of(encumbrance))), ROLLOVER_ERROR_TENANT_HEADER)
      .then().statusCode(204);
    return encumbrance;
  }

}
