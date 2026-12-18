import {
  getAccountReconciliationViolations,
  getBalanceTotalViolations,
  getHalfDoneTransferViolations,
  getNegativeBalanceViolations,
  getPostingTotalViolations,
  getRecipientCreditViolations,
  getRepeatedKeyViolations,
} from './accounting-checks.mjs';
import { readAccountingFacts } from './accounting-facts.mjs';

const CHECKS = [
  { name: 'balance-totals', find: ({ snapshot, ledger }) => getBalanceTotalViolations(snapshot, ledger) },
  { name: 'posting-totals', find: ({ ledger }) => getPostingTotalViolations(ledger) },
  { name: 'account-reconciliation', find: ({ snapshot, ledger }) => getAccountReconciliationViolations(snapshot, ledger) },
  { name: 'half-done-transfers', find: ({ ledger, orchestrator }) => getHalfDoneTransferViolations(orchestrator, ledger) },
  { name: 'repeated-keys', find: ({ ledger, orchestrator }) => getRepeatedKeyViolations(orchestrator, ledger) },
  { name: 'negative-balances', find: ({ ledger }) => getNegativeBalanceViolations(ledger) },
  { name: 'recipient-credits', find: ({ ledger, orchestrator }) => getRecipientCreditViolations(orchestrator, ledger) },
];

export const runAccountingChecks = ({ compose, snapshot }) => {
  const { ledger, orchestrator } = readAccountingFacts({ compose, snapshot });
  return CHECKS.map(({ name, find }) => ({ name, violations: find({ snapshot, ledger, orchestrator }) }));
};

export const formatAccountingReport = (results) =>
  results
    .flatMap(({ name, violations }) =>
      violations.length === 0
        ? [`PASS ${name}`]
        : [`FAIL ${name}: ${violations.length} violation(s)`, ...violations.map((violation) => `  ${JSON.stringify(violation)}`)],
    )
    .join('\n');
