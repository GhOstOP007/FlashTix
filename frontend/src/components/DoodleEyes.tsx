import { useRef } from "react";

import { gsap, prefersReducedMotion, useGSAP } from "@/lib/gsap";

export type DoodleEyeState = "tracking" | "peeking" | "hiding";

interface DoodleEyesProps {
  eyeState: DoodleEyeState;
  /** Normalized horizontal look target in [-1, 1]. */
  gazeX: number;
  /** Normalized vertical look target in [-1, 1]. */
  gazeY: number;
}

const MAX_PUPIL_X = 7.5;
const MAX_PUPIL_Y = 7.5;

export function DoodleEyes({ eyeState, gazeX, gazeY }: DoodleEyesProps) {
  const rootRef = useRef<HTMLDivElement | null>(null);
  const leftPupilRef = useRef<SVGGElement | null>(null);
  const rightPupilRef = useRef<SVGGElement | null>(null);
  const leftHandRef = useRef<SVGGElement | null>(null);
  const rightHandRef = useRef<SVGGElement | null>(null);
  const rightBrowRef = useRef<SVGPathElement | null>(null);

  const leftXTo = useRef<((value: number) => void) | null>(null);
  const leftYTo = useRef<((value: number) => void) | null>(null);
  const rightXTo = useRef<((value: number) => void) | null>(null);
  const rightYTo = useRef<((value: number) => void) | null>(null);

  useGSAP(
    () => {
      if (
        !leftPupilRef.current ||
        !rightPupilRef.current ||
        !leftHandRef.current ||
        !rightHandRef.current
      ) {
        return;
      }

      gsap.set(leftHandRef.current, { y: 48, rotation: -6, transformOrigin: "50% 80%" });
      gsap.set(rightHandRef.current, { y: 48, rotation: 6, transformOrigin: "50% 80%" });

      leftXTo.current = gsap.quickTo(leftPupilRef.current, "x", {
        duration: 0.22,
        ease: "power3.out",
      });
      leftYTo.current = gsap.quickTo(leftPupilRef.current, "y", {
        duration: 0.22,
        ease: "power3.out",
      });
      rightXTo.current = gsap.quickTo(rightPupilRef.current, "x", {
        duration: 0.22,
        ease: "power3.out",
      });
      rightYTo.current = gsap.quickTo(rightPupilRef.current, "y", {
        duration: 0.22,
        ease: "power3.out",
      });
    },
    { scope: rootRef },
  );

  useGSAP(
    () => {
      const clampedX = Math.max(-1, Math.min(1, gazeX)) * MAX_PUPIL_X;
      const clampedY = Math.max(-1, Math.min(1, gazeY)) * MAX_PUPIL_Y;

      if (prefersReducedMotion()) {
        if (leftPupilRef.current && rightPupilRef.current) {
          gsap.set([leftPupilRef.current, rightPupilRef.current], {
            x: clampedX,
            y: clampedY,
          });
        }
        return;
      }

      leftXTo.current?.(clampedX);
      leftYTo.current?.(clampedY);
      rightXTo.current?.(clampedX);
      rightYTo.current?.(clampedY);
    },
    { dependencies: [gazeX, gazeY], scope: rootRef },
  );

  useGSAP(
    () => {
      if (!leftHandRef.current || !rightHandRef.current) {
        return;
      }

      const instant = prefersReducedMotion();
      const duration = instant ? 0 : 0.36;
      const ease = "back.out(1.35)";

      if (eyeState === "hiding") {
        gsap.to(leftHandRef.current, {
          y: 0,
          x: 0,
          rotation: 4,
          duration,
          ease,
          overwrite: "auto",
        });
        gsap.to(rightHandRef.current, {
          y: 0,
          x: 0,
          rotation: -4,
          duration,
          ease,
          overwrite: "auto",
        });
        if (rightBrowRef.current) {
          gsap.to(rightBrowRef.current, { y: 0, duration: instant ? 0 : 0.25 });
        }
      } else if (eyeState === "peeking") {
        gsap.to(leftHandRef.current, {
          y: 0,
          x: 0,
          rotation: 5,
          duration,
          ease,
          overwrite: "auto",
        });
        gsap.to(rightHandRef.current, {
          y: 48,
          x: 6,
          rotation: 10,
          duration,
          ease: "power3.out",
          overwrite: "auto",
        });
        if (rightBrowRef.current) {
          gsap.to(rightBrowRef.current, { y: -2.5, duration: instant ? 0 : 0.25 });
        }
      } else {
        gsap.to(leftHandRef.current, {
          y: 48,
          x: 0,
          rotation: -6,
          duration,
          ease: "power3.out",
          overwrite: "auto",
        });
        gsap.to(rightHandRef.current, {
          y: 48,
          x: 0,
          rotation: 6,
          duration,
          ease: "power3.out",
          overwrite: "auto",
        });
        if (rightBrowRef.current) {
          gsap.to(rightBrowRef.current, { y: 0, duration: instant ? 0 : 0.25 });
        }
      }
    },
    { dependencies: [eyeState], scope: rootRef },
  );

  return (
    <div
      ref={rootRef}
      data-testid="doodle-eyes"
      data-eye-state={eyeState}
      aria-hidden="true"
      className="relative mb-1 flex h-[76px] w-[148px] items-center justify-center overflow-hidden rounded-2xl border bg-muted/40 shadow-inner"
    >
      <svg
        viewBox="0 0 140 76"
        className="size-full overflow-visible select-none"
      >
        {/* Subtle doodle eyebrows */}
        <path
          d="M 28 13 Q 44 7 60 13"
          fill="none"
          className="stroke-foreground"
          strokeWidth="2.4"
          strokeLinecap="round"
        />
        <path
          ref={rightBrowRef}
          d="M 80 13 Q 96 7 112 13"
          fill="none"
          className="stroke-foreground"
          strokeWidth="2.4"
          strokeLinecap="round"
        />

        {/* Left doodle eye */}
        <g>
          <ellipse
            cx="44"
            cy="37"
            rx="17"
            ry="20"
            fill="#ffffff"
            className="stroke-foreground"
            strokeWidth="2.6"
          />
          <g ref={leftPupilRef} data-testid="doodle-pupil-left">
            <circle cx="44" cy="37" r="6.8" fill="#0f172a" />
            <circle cx="46.4" cy="34.5" r="2.2" fill="#ffffff" />
          </g>
        </g>

        {/* Right doodle eye */}
        <g>
          <ellipse
            cx="96"
            cy="37"
            rx="17"
            ry="20"
            fill="#ffffff"
            className="stroke-foreground"
            strokeWidth="2.6"
          />
          <g ref={rightPupilRef} data-testid="doodle-pupil-right">
            <circle cx="96" cy="37" r="6.8" fill="#0f172a" />
            <circle cx="98.4" cy="34.5" r="2.2" fill="#ffffff" />
          </g>
        </g>

        {/* Left doodle hand */}
        <g ref={leftHandRef} data-testid="doodle-hand-left">
          <rect
            x="22"
            y="14"
            width="44"
            height="54"
            rx="18"
            className="fill-card stroke-foreground"
            strokeWidth="2.6"
          />
          <path
            d="M 35 16 L 35 28 M 44 15 L 44 27 M 53 16 L 53 28"
            fill="none"
            className="stroke-foreground"
            strokeWidth="2.2"
            strokeLinecap="round"
          />
        </g>

        {/* Right doodle hand */}
        <g ref={rightHandRef} data-testid="doodle-hand-right">
          <rect
            x="74"
            y="14"
            width="44"
            height="54"
            rx="18"
            className="fill-card stroke-foreground"
            strokeWidth="2.6"
          />
          <path
            d="M 87 16 L 87 28 M 96 15 L 96 27 M 105 16 L 105 28"
            fill="none"
            className="stroke-foreground"
            strokeWidth="2.2"
            strokeLinecap="round"
          />
        </g>
      </svg>
    </div>
  );
}
