import { Clock3, X } from "lucide-react";
import { useCallback, useEffect, useId, useRef } from "react";
import { useTranslation } from "react-i18next";
import "./SearchHistory.css";

type SearchHistoryProps = {
  items: string[];
  onSelect: (value: string) => void;
  onRemove: (value: string) => void;
};

export function SearchHistory({ items, onSelect, onRemove }: SearchHistoryProps) {
  const { t } = useTranslation();
  const trigger = useRef<HTMLButtonElement>(null);
  const popup = useRef<HTMLDivElement>(null);
  const id = useId();
  const title = t("common.search_history", "Search history");

  const positionHistory = useCallback(() => {
    if (!trigger.current || !popup.current) return;
    const anchor = trigger.current.getBoundingClientRect();
    const { clientWidth, clientHeight } = document.documentElement;
    const width = Math.min(400, clientWidth * 0.9);
    const gutter = 8;
    const roomBelow = clientHeight - anchor.bottom - gutter * 2;
    const placeAbove = roomBelow < 160 && anchor.top > roomBelow;
    const left = Math.max(gutter, Math.min(anchor.right - width, clientWidth - width - gutter));
    Object.assign(popup.current.style, {
      left: `${left}px`,
      top: placeAbove ? "auto" : `${anchor.bottom + gutter}px`,
      bottom: placeAbove ? `${clientHeight - anchor.top + gutter}px` : "auto",
      maxHeight: `${Math.max(64, Math.min(320, placeAbove ? anchor.top - gutter * 2 : roomBelow))}px`
    });
  }, []);

  useEffect(() => {
    function positionIfOpen() {
      if (popup.current?.matches(":popover-open")) positionHistory();
    }
    window.addEventListener("resize", positionIfOpen);
    window.addEventListener("scroll", positionIfOpen, true);
    return () => {
      window.removeEventListener("resize", positionIfOpen);
      window.removeEventListener("scroll", positionIfOpen, true);
    };
  }, [positionHistory]);

  return (
    <>
      <button ref={trigger} type="button" className="search-history-trigger"
        popoverTarget={id} onClick={positionHistory} aria-label={title} title={title}>
        <Clock3 size={16} aria-hidden="true" />
      </button>
      <div ref={popup} id={id} className="search-history-popup" popover="auto" aria-labelledby={`${id}-title`}>
        <div className="search-history-title" id={`${id}-title`}>{title}</div>
        {items.length === 0 ? (
          <p>{t("common.search_history_empty", "Your recent searches will show up here.")}</p>
        ) : items.map((value) => (
          <div className="search-history-row" key={value}>
            <button type="button" title={value} className="search-history-value" onClick={() => {
              popup.current?.hidePopover();
              onSelect(value);
            }}>{value}</button>
            <button type="button" className="search-history-remove"
              title={t("common.remove_search_history_entry", "Remove from search history")}
              aria-label={t("common.remove_search_history_entry", "Remove from search history")}
              onClick={() => onRemove(value)}><X size={14} aria-hidden="true" /></button>
          </div>
        ))}
      </div>
    </>
  );
}
