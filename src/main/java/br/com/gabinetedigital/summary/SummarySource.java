package br.com.gabinetedigital.summary;

/** Read-only port implemented by each local or external summary source. */
public interface SummarySource {
    SummarySourceId sourceId();
    SummarySourceResult read(SummaryRequest request);
}
