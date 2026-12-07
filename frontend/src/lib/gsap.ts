import { useGSAP } from "@gsap/react";
import gsap from "gsap";
import { Observer } from "gsap/Observer";
import { ScrollTrigger } from "gsap/ScrollTrigger";

gsap.registerPlugin(useGSAP, ScrollTrigger, Observer);

export function prefersReducedMotion(): boolean {
  if (typeof window === "undefined") {
    return false;
  }
  return window.matchMedia("(prefers-reduced-motion: reduce)").matches;
}

export function applyPointerTilt(
  element: HTMLElement,
  clientX: number,
  clientY: number,
  maxTilt = 6,
  liftY = -4,
) {
  if (prefersReducedMotion()) {
    return;
  }

  const rect = element.getBoundingClientRect();
  if (rect.width === 0 || rect.height === 0) {
    return;
  }

  const normalizedX = (clientX - rect.left) / rect.width - 0.5;
  const normalizedY = (clientY - rect.top) / rect.height - 0.5;

  gsap.to(element, {
    rotateY: normalizedX * maxTilt * 2,
    rotateX: -normalizedY * maxTilt * 2,
    y: liftY,
    transformPerspective: 900,
    transformOrigin: "center center",
    duration: 0.28,
    ease: "power2.out",
    overwrite: "auto",
  });
}

export function resetPointerTilt(element: HTMLElement) {
  gsap.to(element, {
    rotateX: 0,
    rotateY: 0,
    y: 0,
    duration: 0.45,
    ease: "power3.out",
    overwrite: "auto",
  });
}

export { gsap, Observer, ScrollTrigger, useGSAP };
