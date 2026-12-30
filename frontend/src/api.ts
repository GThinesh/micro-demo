import { accessToken } from './auth';
import type {
  AuditAnchor,
  AuditRecord,
  AuditVerification,
  BookDetail,
  BookSummary,
  Copy,
  Fine,
  Hold,
  Loan,
  Member,
  MemberFinesResponse,
  MemberNotificationsResponse,
  Notification,
  SearchResponse,
} from './types';

const BASE = '/api/bff/catalog';
const SEARCH_BASE = '/api/bff/search';
const MEMBERS_BASE = '/api/bff/members';
const CIRCULATION_BASE = '/api/bff/circulation';
const FINES_BASE = '/api/bff/fines';
const NOTIFICATIONS_BASE = '/api/bff/notifications';

async function getJson<T>(url: string): Promise<T> {
  const response = await fetch(url);
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<T>;
}

async function errorMessage(response: Response): Promise<string> {
  try {
    const body = (await response.json()) as {
      detail?: string;
      message?: string;
      errors?: Record<string, string>;
    };
    if (body.errors && Object.keys(body.errors).length > 0) {
      return Object.entries(body.errors)
        .map(([field, message]) => `${field}: ${message}`)
        .join('; ');
    }
    if (body.detail) {
      return body.detail;
    }
    if (body.message) {
      return body.message;
    }
  } catch {
    // Fall through to the generic status message when the body is not JSON.
  }
  return `Request failed with HTTP ${response.status}`;
}

async function authorizationHeader(): Promise<Record<string, string>> {
  const token = await accessToken();
  return token ? { Authorization: `Bearer ${token}` } : {};
}

export function fetchBooks(): Promise<BookSummary[]> {
  return getJson<BookSummary[]>(`${BASE}/books`);
}

export function fetchBook(id: string): Promise<BookDetail> {
  return getJson<BookDetail>(`${BASE}/books/${encodeURIComponent(id)}`);
}

export function searchBooks(query: string): Promise<SearchResponse> {
  return getJson<SearchResponse>(`${SEARCH_BASE}/books?q=${encodeURIComponent(query)}`);
}

export interface CreateBookInput {
  title: string;
  author: string;
  isbn: string;
  subject: string;
  description?: string;
}

export async function createBook(input: CreateBookInput): Promise<BookDetail> {
  return authJsonMutation<BookDetail>(`${BASE}/books`, 'POST', input);
}

export async function updateBook(id: string, input: CreateBookInput): Promise<BookDetail> {
  return authJsonMutation<BookDetail>(`${BASE}/books/${encodeURIComponent(id)}`, 'PUT', input);
}

async function authJsonMutation<T>(url: string, method: string, body: unknown): Promise<T> {
  const authHeaders = await authorizationHeader();
  const response = await fetch(url, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...authHeaders,
    },
    body: JSON.stringify(body),
  });
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<T>;
}

export async function addCopy(bookId: string, barcode: string): Promise<Copy> {
  return authJsonMutation<Copy>(`${BASE}/books/${encodeURIComponent(bookId)}/copies`, 'POST', { barcode });
}

export async function updateCopy(
  bookId: string,
  copyId: string,
  input: { barcode: string; available: boolean },
): Promise<Copy> {
  return authJsonMutation<Copy>(
    `${BASE}/books/${encodeURIComponent(bookId)}/copies/${encodeURIComponent(copyId)}`,
    'PUT',
    input,
  );
}

async function uploadMedia(bookId: string, kind: 'cover' | 'ebook', file: File): Promise<BookDetail> {
  const authHeaders = await authorizationHeader();
  const body = new FormData();
  body.append('file', file);
  const response = await fetch(`${BASE}/books/${encodeURIComponent(bookId)}/${kind}`, {
    method: 'PUT',
    headers: authHeaders,
    body,
  });
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<BookDetail>;
}

export function uploadCover(bookId: string, file: File): Promise<BookDetail> {
  return uploadMedia(bookId, 'cover', file);
}

export function uploadEbook(bookId: string, file: File): Promise<BookDetail> {
  return uploadMedia(bookId, 'ebook', file);
}

async function authGetJson<T>(url: string): Promise<T> {
  const authHeaders = await authorizationHeader();
  const response = await fetch(url, { headers: authHeaders });
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<T>;
}

async function postMemberAction(url: string): Promise<Member> {
  const authHeaders = await authorizationHeader();
  const response = await fetch(url, { method: 'POST', headers: authHeaders });
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<Member>;
}

export function fetchMyProfile(): Promise<Member> {
  return authGetJson<Member>(`${MEMBERS_BASE}/me`);
}

export function fetchMembers(): Promise<Member[]> {
  return authGetJson<Member[]>(MEMBERS_BASE);
}

export function suspendMember(id: string): Promise<Member> {
  return postMemberAction(`${MEMBERS_BASE}/${encodeURIComponent(id)}/suspend`);
}

export function reactivateMember(id: string): Promise<Member> {
  return postMemberAction(`${MEMBERS_BASE}/${encodeURIComponent(id)}/reactivate`);
}

export function fetchMyLoans(): Promise<Loan[]> {
  return authGetJson<Loan[]>(`${CIRCULATION_BASE}/loans`);
}

export function borrowBook(bookId: string): Promise<Loan> {
  return authJsonMutation<Loan>(`${CIRCULATION_BASE}/loans`, 'POST', { bookId });
}

export async function returnLoan(id: string): Promise<Loan> {
  const authHeaders = await authorizationHeader();
  const response = await fetch(`${CIRCULATION_BASE}/loans/${encodeURIComponent(id)}/return`, {
    method: 'POST',
    headers: authHeaders,
  });
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<Loan>;
}

export function fetchMyHolds(): Promise<Hold[]> {
  return authGetJson<Hold[]>(`${CIRCULATION_BASE}/holds`);
}

export function placeHold(bookId: string): Promise<Hold> {
  return authJsonMutation<Hold>(`${CIRCULATION_BASE}/holds`, 'POST', { bookId });
}

export function collectHold(id: string): Promise<Loan> {
  return authPostJson<Loan>(`${CIRCULATION_BASE}/holds/${encodeURIComponent(id)}/collect`);
}

export function fetchAuditRecords(): Promise<AuditRecord[]> {
  return authGetJson<AuditRecord[]>(`${CIRCULATION_BASE}/audit`);
}

export function verifyAudit(): Promise<AuditVerification> {
  return authGetJson<AuditVerification>(`${CIRCULATION_BASE}/audit/verify`);
}

export function writeAuditAnchor(): Promise<AuditAnchor> {
  return authPostJson<AuditAnchor>(`${CIRCULATION_BASE}/audit/anchors`);
}

export function fetchMyFines(): Promise<MemberFinesResponse> {
  return authGetJson<MemberFinesResponse>(`${FINES_BASE}/me`);
}

export async function payFine(id: string): Promise<Fine> {
  const authHeaders = await authorizationHeader();
  const response = await fetch(`${FINES_BASE}/${encodeURIComponent(id)}/pay`, {
    method: 'POST',
    headers: authHeaders,
  });
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<Fine>;
}

async function authPostJson<T>(url: string): Promise<T> {
  const authHeaders = await authorizationHeader();
  const response = await fetch(url, { method: 'POST', headers: authHeaders });
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  return response.json() as Promise<T>;
}

export function fetchMyNotifications(): Promise<MemberNotificationsResponse> {
  return authGetJson<MemberNotificationsResponse>(`${NOTIFICATIONS_BASE}/me`);
}

export function markNotificationRead(id: string): Promise<Notification> {
  return authPostJson<Notification>(`${NOTIFICATIONS_BASE}/${encodeURIComponent(id)}/read`);
}

export function markAllNotificationsRead(): Promise<{ updated: number }> {
  return authPostJson<{ updated: number }>(`${NOTIFICATIONS_BASE}/me/read-all`);
}
