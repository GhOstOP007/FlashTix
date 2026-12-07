import { useRef, useState } from "react";
import { toast } from "sonner";
import { AlertTriangle, CheckCircle2, CreditCard, Loader2 } from "lucide-react";

import { Alert, AlertDescription } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { extractApiError, toFriendlyError } from "@/lib/apiError";

const API_BASE = "/api";
const CHECKOUT_SCRIPT = "https://checkout.razorpay.com/v1/checkout.js";

type CheckoutSuccess = {
  razorpay_payment_id: string;
  razorpay_order_id: string;
  razorpay_signature: string;
};

type RazorpayFailure = {
  error?: {
    code?: string;
    description?: string;
    reason?: string;
  };
};

type RazorpayInstance = {
  open: () => void;
  on: (
    event: "payment.failed",
    callback: (response: RazorpayFailure) => void,
  ) => void;
};

type RazorpayOptions = {
  key: string;
  amount: number;
  currency: string;
  name: string;
  description: string;
  order_id: string;
  prefill?: {
    name?: string;
    email?: string;
  };
  theme?: {
    color?: string;
  };
  modal?: {
    ondismiss?: () => void;
  };
  handler: (response: CheckoutSuccess) => void;
};

type RazorpayConstructor = new (options: RazorpayOptions) => RazorpayInstance;

declare global {
  interface Window {
    Razorpay?: RazorpayConstructor;
  }
}

export type PaymentOrder = {
  orderId: string;
  reservationId: string;
  providerOrderId: string | null;
  amountPaise: number;
  currency: string;
  status: string;
  razorpayKeyId: string;
  checkoutEligible: boolean;
};

export type FulfillmentResult = {
  paymentOrderId: string;
  reservationId: string;
  reservationStatus: string;
  paymentOrderStatus: string;
  outcome: string;
  replay: boolean;
};

type Props = {
  reservationId: string;
  accessToken: string;
  expiresAt?: string;
  customerName?: string;
  customerEmail?: string;
  onConfirmed?: (result: FulfillmentResult) => void;
};

let checkoutScriptPromise: Promise<void> | null = null;

function loadCheckoutScript(): Promise<void> {
  if (window.Razorpay) {
    return Promise.resolve();
  }

  if (checkoutScriptPromise) {
    return checkoutScriptPromise;
  }

  checkoutScriptPromise = new Promise<void>((resolve, reject) => {
    const existing = document.querySelector<HTMLScriptElement>(
      `script[src="${CHECKOUT_SCRIPT}"]`,
    );

    const script = existing ?? document.createElement("script");

    const onLoad = () => {
      cleanup();

      if (window.Razorpay) {
        resolve();
      } else {
        reject(new Error("Razorpay Checkout did not initialize."));
      }
    };

    const onError = () => {
      cleanup();

      script.remove();

      reject(new Error("Unable to load Razorpay Checkout."));
    };

    const cleanup = () => {
      script.removeEventListener("load", onLoad);
      script.removeEventListener("error", onError);
    };

    script.addEventListener("load", onLoad);
    script.addEventListener("error", onError);

    if (!existing) {
      script.src = CHECKOUT_SCRIPT;
      script.async = true;

      document.body.appendChild(script);
    }
  }).catch((error: unknown) => {
    checkoutScriptPromise = null;
    throw error;
  });

  return checkoutScriptPromise;
}

async function requestJson<T>(
  url: string,
  accessToken: string,
  method: "GET" | "POST" = "GET",
  body?: unknown,
): Promise<T> {
  const response = await fetch(url, {
    method,
    headers: {
      Authorization: `Bearer ${accessToken}`,
      ...(body === undefined ? {} : { "Content-Type": "application/json" }),
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });

  if (!response.ok) {
    throw new Error(await extractApiError(response, "payment"));
  }

  return (await response.json()) as T;
}

function reservationExpired(expiresAt?: string): boolean {
  if (!expiresAt) {
    return false;
  }

  const timestamp = Date.parse(expiresAt);

  return !Number.isFinite(timestamp) || timestamp <= Date.now();
}

export default function RazorpayCheckoutButton({
  reservationId,
  accessToken,
  expiresAt,
  customerName = "",
  customerEmail = "",
  onConfirmed,
}: Props) {
  const [loading, setLoading] = useState(false);
  const [confirmed, setConfirmed] = useState(false);
  const [message, setMessage] = useState("");
  const [needsReview, setNeedsReview] = useState(false);

  const busyRef = useRef(false);

  async function startPayment() {
    if (busyRef.current || loading || confirmed || needsReview) {
      return;
    }

    if (!reservationId || !accessToken) {
      const msg = "Please sign in and reserve your seats first.";
      setMessage(msg);
      toast.warning(msg);
      return;
    }

    if (reservationExpired(expiresAt)) {
      const msg =
        "Your seat reservation has expired. Please select your seats again.";
      setMessage(msg);
      toast.warning(msg);
      return;
    }

    busyRef.current = true;
    setLoading(true);
    setMessage("Preparing secure Test Mode Checkout...");

    try {
      await loadCheckoutScript();

      const order = await requestJson<PaymentOrder>(
        `${API_BASE}/dev/razorpay/orders`,
        accessToken,
        "POST",
        { reservationId },
      );

      if (
        !order.checkoutEligible ||
        order.status !== "CREATED" ||
        !order.providerOrderId ||
        !order.razorpayKeyId?.startsWith("rzp_test_") ||
        order.reservationId !== reservationId ||
        order.amountPaise <= 0 ||
        order.currency !== "INR"
      ) {
        throw new Error("The payment order is not eligible for Checkout.");
      }

      if (reservationExpired(expiresAt)) {
        throw new Error("Your reservation has expired. Please book again.");
      }

      if (!window.Razorpay) {
        throw new Error("Razorpay Checkout is unavailable.");
      }

      let callbackReceived = false;
      let paymentFailed = false;

      const checkout = new window.Razorpay({
        key: order.razorpayKeyId,
        amount: order.amountPaise,
        currency: order.currency,
        name: "FlashTix",
        description: "Movie ticket booking",
        order_id: order.providerOrderId,

        prefill: {
          name: customerName,
          email: customerEmail,
        },

        theme: {
          color: "#4f46e5",
        },

        modal: {
          ondismiss: () => {
            if (!callbackReceived) {
              const dismissMsg = paymentFailed
                ? "The payment attempt failed. Check your payment status before retrying."
                : "Checkout was closed. No booking confirmation has been received.";
              setMessage(dismissMsg);
              if (paymentFailed) {
                toast.error(dismissMsg);
              } else {
                toast.warning(dismissMsg);
              }

              setLoading(false);
              busyRef.current = false;
            }
          },
        },

        handler: async (response: CheckoutSuccess) => {
          callbackReceived = true;

          setMessage(
            "Payment returned by Razorpay. " +
              "Verifying and confirming your booking...",
          );

          try {
            if (response.razorpay_order_id !== order.providerOrderId) {
              throw new Error("Checkout order ID mismatch.");
            }

            const result = await requestJson<FulfillmentResult>(
              `${API_BASE}/dev/razorpay/orders/` +
                `${order.orderId}/verify-checkout`,
              accessToken,
              "POST",
              {
                razorpay_payment_id: response.razorpay_payment_id,
                razorpay_order_id: response.razorpay_order_id,
                razorpay_signature: response.razorpay_signature,
              },
            );

            if (
              result.reservationStatus === "CONFIRMED" &&
              result.paymentOrderStatus === "SUCCEEDED" &&
              result.reservationId === reservationId
            ) {
              setConfirmed(true);
              setMessage("Payment verified! Your tickets are confirmed.");

              onConfirmed?.(result);
            } else {
              setNeedsReview(true);
              const reviewMsg =
                "Payment was reported, but your seats could not be confirmed. Do not pay again. Check My Bookings and contact support.";
              setMessage(reviewMsg);
              toast.warning(reviewMsg);
            }
          } catch {
            setNeedsReview(true);
            const verifyErrMsg =
              "Razorpay returned a payment, but FlashTix could not verify the booking result. Do not make another payment. Check My Bookings and contact support.";
            setMessage(verifyErrMsg);
            toast.error(verifyErrMsg);
          } finally {
            setLoading(false);
            busyRef.current = false;
          }
        },
      });

      checkout.on("payment.failed", (response: RazorpayFailure) => {
        paymentFailed = true;

        const failMsg =
          response.error?.description ||
          "Payment failed. Check the payment status before trying again.";
        setMessage(failMsg);
        toast.error(failMsg);
      });

      setMessage("Complete your Razorpay test payment.");

      checkout.open();
    } catch (error) {
      const msg = toFriendlyError(
        error,
        "Unable to start Razorpay Checkout. Please try again.",
      );
      setMessage(msg);
      toast.error(msg);

      setLoading(false);
      busyRef.current = false;
    }
  }

  return (
    <div className="space-y-3">
      <Button
        type="button"
        size="lg"
        className={
          confirmed
            ? "w-full bg-emerald-600 text-white hover:bg-emerald-600"
            : "w-full"
        }
        onClick={startPayment}
        disabled={loading || confirmed || needsReview}
      >
        {confirmed ? (
          <CheckCircle2 className="size-4" />
        ) : needsReview ? (
          <AlertTriangle className="size-4" />
        ) : loading ? (
          <Loader2 className="size-4 animate-spin" />
        ) : (
          <CreditCard className="size-4" />
        )}
        {confirmed
          ? "Booking Confirmed"
          : needsReview
            ? "Payment Under Review"
            : loading
              ? "Processing..."
              : "Pay with Razorpay (Test Mode)"}
      </Button>

      {message && (
        <Alert
          role="status"
          aria-live="polite"
          className={
            needsReview
              ? "border-amber-500/40 bg-amber-500/10 text-amber-700 dark:text-amber-300"
              : confirmed
                ? "border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300"
                : ""
          }
        >
          <AlertDescription className="text-xs leading-relaxed">
            {message}
          </AlertDescription>
        </Alert>
      )}
    </div>
  );
}
