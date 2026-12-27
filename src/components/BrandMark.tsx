import { useEffect, useId, useRef } from "react";

const RING = "M17 62a47 14 0 1 0 94 0a47 14 0 1 0 -94 0";
const LETTERS = ["A", "g", "?", "s", "M"];
const ORBIT_SECONDS = 7;

/**
 * Orbit mark (concept 1 in docs/logo-concepts.html): letters circle the mic, spinning only while `playing`.
 * `compact` is for small sizes: a bigger, bolder mic alone at rest, larger letters that fade in on play.
 */
export default function BrandMark({
  size = 32,
  playing = false,
  compact = false,
}: {
  size?: number;
  playing?: boolean;
  compact?: boolean;
}) {
  const letters = compact ? LETTERS.filter((ch) => ch !== "?") : LETTERS;
  const ref = useRef<SVGSVGElement>(null);
  const id = useId().replace(/:/g, "");

  useEffect(() => {
    const svg = ref.current;
    if (!svg) return;
    if (playing) svg.unpauseAnimations();
    else svg.pauseAnimations();
  }, [playing]);

  // Two copies of the ring: the back half sits behind the mic, the front half over it.
  const layer = (half: "back" | "front") => (
    <g clipPath={`url(#${half}${id})`} opacity={half === "back" ? 0.38 : 1}>
      <path d={RING} fill="none" stroke="#5aa9ff" strokeOpacity={0.5} strokeWidth={compact ? 2.6 : 1.4} />
      {letters.map((ch, i) => (
        <text
          key={ch}
          fontFamily="Inter, Segoe UI, sans-serif"
          fontWeight={700}
          fontSize={compact ? 21 : 11.5}
          fill="#fff"
          textAnchor="middle"
          dominantBaseline="central"
          transform="rotate(16)"
        >
          {ch}
          <animateMotion
            dur={`${ORBIT_SECONDS}s`}
            repeatCount="indefinite"
            begin={`-${((i / letters.length + 0.12) * ORBIT_SECONDS).toFixed(2)}s`}
            path={RING}
          />
        </text>
      ))}
    </g>
  );

  return (
    <svg
      ref={ref}
      className={`brand-mark${compact ? " brand-mark--compact" : ""}${playing ? " is-playing" : ""}`}
      width={size}
      height={size}
      viewBox="0 0 128 128"
      aria-hidden
    >
      <defs>
        <clipPath id={`back${id}`}>
          <rect x="0" y="-30" width="128" height="92" />
        </clipPath>
        <clipPath id={`front${id}`}>
          <rect x="0" y="62" width="128" height="90" />
        </clipPath>
      </defs>
      <rect width="128" height="128" rx="28" fill="#0a0a0a" />
      <g className="brand-orbit" transform="rotate(-16 64 62)">{layer("back")}</g>
      <g transform={compact ? "translate(64 64) scale(1.24) translate(-64 -64)" : undefined}>
      <rect x="50" y="28" width="28" height="48" rx="14" fill="#fff" />
      <path
        d="M57 44h14M57 51h14M57 58h14"
        stroke="#0a0a0a"
        strokeOpacity={0.35}
        strokeWidth={2.5}
        strokeLinecap="round"
      />
      <path
        d="M40 62v3a24 24 0 0 0 48 0v-3M64 89v11M53 100h22"
        fill="none"
        stroke="#5aa9ff"
        strokeWidth={compact ? 6 : 5}
        strokeLinecap="round"
        strokeLinejoin="round"
      />
      </g>
      <g className="brand-orbit" transform="rotate(-16 64 62)">{layer("front")}</g>
    </svg>
  );
}
