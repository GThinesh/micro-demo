export interface BookSummary {
  id: string;
  title: string;
  author: string;
  isbn: string;
  subject: string;
  coverUrl?: string | null;
  ebookUrl?: string | null;
  totalCopies: number;
  availableCopies: number;
}

export interface Copy {
  id: string;
  barcode: string;
  available: boolean;
}

export interface SearchResponse {
  query: string;
  hits: BookSummary[];
  estimatedTotalHits: number;
  limit: number;
}

export interface BookDetail extends BookSummary {
  description: string | null;
  copies: Copy[];
  createdAt: string;
  updatedAt: string;
}

export type MemberStatus = 'ACTIVE' | 'SUSPENDED' | 'DELINQUENT';

export interface Member {
  id: string;
  username: string;
  displayName: string;
  status: MemberStatus;
  email: string;
  phone: string;
  address: string;
  createdAt: string;
  updatedAt: string;
}

export type LoanStatus = 'ACTIVE' | 'RETURNED';

export type BorrowSagaState =
  | 'STARTED'
  | 'MEMBER_VERIFIED'
  | 'COPIES_RESERVED'
  | 'LOAN_CREATED'
  | 'COMPLETED'
  | 'FAILED'
  | 'COMPENSATING'
  | 'COMPENSATED';

export interface Loan {
  id: string;
  memberId: string;
  memberUsername: string;
  bookId: string;
  bookTitle: string | null;
  bookAuthor: string | null;
  copyId: string;
  borrowedAt: string;
  dueAt: string;
  returnedAt: string | null;
  status: LoanStatus;
  sagaId: string;
  sagaState: BorrowSagaState | null;
}

export type HoldStatus = 'WAITING' | 'READY' | 'FULFILLED' | 'EXPIRED';

export interface Hold {
  id: string;
  memberId: string;
  memberUsername: string;
  bookId: string;
  bookTitle: string | null;
  bookAuthor: string | null;
  copyId: string | null;
  status: HoldStatus;
  position: number | null;
  createdAt: string;
  readyAt: string | null;
  expiresAt: string | null;
  collectedAt: string | null;
}

export type FineStatus = 'UNPAID' | 'PAID';

export interface Fine {
  id: string;
  loanId: string;
  memberId: string;
  bookId: string;
  copyId: string | null;
  dailyRate: number;
  accruedDays: number;
  accruedAmount: number;
  paidAmount: number;
  outstanding: number;
  currency: string;
  status: FineStatus;
  createdAt: string;
  updatedAt: string;
}

export interface MemberFinesResponse {
  memberId: string;
  fines: Fine[];
  totalOutstanding: number;
  currency: string;
  dailyRate: number;
  delinquencyThreshold: number;
  delinquent: boolean;
}

export type EmailStatus = 'PENDING' | 'SENT' | 'FAILED';

export interface Notification {
  id: string;
  memberId: string;
  eventType: string;
  title: string;
  body: string;
  sourceEventId: string;
  emailStatus: EmailStatus;
  emailAttempts: number;
  createdAt: string;
  readAt: string | null;
  unread: boolean;
}

export interface MemberNotificationsResponse {
  memberId: string;
  username: string;
  notifications: Notification[];
  unreadCount: number;
}

export interface AuditRecord {
  id: string;
  seq: number;
  eventType: string;
  aggregateType: string;
  aggregateId: string;
  actor: string;
  occurredAt: string;
  payload: string;
  prevHash: string;
  hash: string;
}

export interface AuditVerification {
  valid: boolean;
  recordsChecked: number;
  tamperedPosition: number | null;
  tamperedRecordId: string | null;
  expectedHash: string | null;
  actualHash: string | null;
  message: string;
}

export interface AuditAnchor {
  date: string;
  chainHead: string;
  recordCount: number;
  anchoredAt: string;
  bucket: string;
  key: string;
}
