export type ApiErrorContext =
  | "login"
  | "register"
  | "forgot-password"
  | "reset-password"
  | "reservation"
  | "payment"
  | "events"
  | "tickets"
  | "scanner"
  | "admin"
  | "general";

const GENERIC_SERVER_PHRASES = new Set([
  "unauthorized",
  "forbidden",
  "bad request",
  "not found",
  "conflict",
  "internal server error",
  "too many requests",
  "service unavailable",
  "no message available",
  "error",
]);

function cleanServerMessage(raw: unknown): string | null {
  if (typeof raw !== "string") {
    return null;
  }
  const trimmed = raw.trim();
  if (!trimmed) {
    return null;
  }
  const lower = trimmed.toLowerCase();
  if (
    GENERIC_SERVER_PHRASES.has(lower) ||
    /^request failed/i.test(trimmed) ||
    /http\s+\d{3}/i.test(trimmed)
  ) {
    return null;
  }
  return trimmed;
}

function defaultMessageForStatus(
  status: number,
  context: ApiErrorContext,
): string {
  switch (status) {
    case 400:
    case 422:
      if (context === "login" || context === "register") {
        return "Please enter a valid email address and password.";
      }
      if (context === "reset-password") {
        return "Please enter a valid reset token and a new password (8–72 characters).";
      }
      if (context === "reservation") {
        return "Please select between 1 and 6 valid seats for an upcoming show.";
      }
      return "Some details look invalid. Please review your input and try again.";

    case 401:
      if (context === "login") {
        return "Incorrect email or password. Please check your credentials and try again.";
      }
      return "Your session has expired. Please sign in again.";

    case 403:
      return "You don't have permission to perform this action, or your account is disabled.";

    case 404:
      if (context === "events") {
        return "This event or showtime could not be found.";
      }
      if (context === "reservation") {
        return "This reservation could not be found.";
      }
      if (context === "tickets") {
        return "Ticket details could not be found.";
      }
      return "The requested item could not be found.";

    case 409:
      if (context === "register") {
        return "An account with this email already exists. Try signing in instead.";
      }
      if (context === "reservation") {
        return "One or more selected seats are no longer available. Please choose different seats.";
      }
      if (context === "payment") {
        return "This payment or reservation state has changed. Check My Bookings before retrying.";
      }
      return "This action conflicts with a recent change. Please refresh and try again.";

    case 410:
      return "This hold or link has expired. Please start again.";

    case 429:
      return "Too many attempts in a short time. Please wait a minute and try again.";

    default:
      if (status >= 500) {
        return "Our servers hit a temporary snag. Please try again in a moment.";
      }
      return "Something unexpected went wrong. Please try again.";
  }
}

export async function extractApiError(
  response: Response,
  context: ApiErrorContext = "general",
): Promise<string> {
  try {
    const body: unknown = await response.json();
    if (body && typeof body === "object") {
      const record = body as Record<string, unknown>;

      const detail = cleanServerMessage(record.detail);
      if (detail) {
        return detail;
      }

      const message = cleanServerMessage(record.message);
      if (message) {
        return message;
      }

      if (Array.isArray(record.errors) && record.errors.length > 0) {
        const first = record.errors[0];
        if (first && typeof first === "object") {
          const fieldMsg = cleanServerMessage(
            (first as Record<string, unknown>).defaultMessage,
          );
          if (fieldMsg) {
            return fieldMsg;
          }
        }
      }
    }
  } catch {
    // No JSON body available — fall back to status-based human copy.
  }

  return defaultMessageForStatus(response.status, context);
}

export function toFriendlyError(
  err: unknown,
  fallback = "Something went wrong. Please try again.",
): string {
  if (!(err instanceof Error)) {
    return fallback;
  }

  const msg = err.message.trim();
  if (!msg) {
    return fallback;
  }

  if (
    /failed to fetch/i.test(msg) ||
    /networkerror/i.test(msg) ||
    /load failed/i.test(msg)
  ) {
    return "Unable to reach FlashTix servers. Please check your connection and try again.";
  }

  if (/http\s+\d{3}/i.test(msg) || /^request failed/i.test(msg)) {
    return fallback;
  }

  return msg;
}
