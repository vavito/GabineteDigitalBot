-- LLM usage can originate from attachment extraction before an assistant request exists.
alter table llm_call_metrics
    drop constraint llm_call_metrics_request_id_fkey;
