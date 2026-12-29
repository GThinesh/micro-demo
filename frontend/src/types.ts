export interface BookSummary {
  id: string;
  title: string;
  author: string;
  isbn: string;
  subject: string;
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
