import type { BookSummary } from './types';

export function availabilityLabel(book: Pick<BookSummary, 'totalCopies' | 'availableCopies'>): string {
  if (book.totalCopies === 0) {
    return 'No copies yet';
  }
  if (book.availableCopies === 0) {
    return `All ${book.totalCopies} copies on loan`;
  }
  return `${book.availableCopies} of ${book.totalCopies} copies available`;
}
