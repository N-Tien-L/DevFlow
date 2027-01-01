/** Mirrors io.devflow.ai.api.DeadlineRisks and ProjectHome.AtRiskTask. */

export type RiskSeverity = 'LOW' | 'MEDIUM' | 'HIGH';

export type RiskReasonCode =
  | 'OVERDUE'
  | 'NOT_STARTED'
  | 'NOT_FINISHED'
  | 'SLOW_PACE'
  | 'LARGE'
  | 'URGENT'
  | 'BLOCKED'
  | 'CI_FAILED';

export interface RiskReason {
  code: RiskReasonCode;
  /** Whole hours until (or past) the due date. */
  hours: number;
}

export interface RiskLabel {
  taskId: string;
  severity: RiskSeverity;
  reasons: RiskReason[];
}

export interface DeadlineRisks {
  gitKnown: boolean;
  items: RiskLabel[];
}
