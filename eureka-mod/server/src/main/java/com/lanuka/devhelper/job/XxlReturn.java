package com.lanuka.devhelper.job;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Wire-compatible replica of xxl-job 2.3.0 com.xxl.job.core.biz.model.ReturnT.
 * Executors parse our responses with Gson, so field names and the success code
 * must match exactly; NON_NULL mirrors Gson's omission of null fields.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class XxlReturn<T> {

    public static final int SUCCESS_CODE = 200;
    public static final int FAIL_CODE = 500;

    private int code;
    private String msg;
    private T content;

    public XxlReturn() {
    }

    public XxlReturn(int code, String msg) {
        this.code = code;
        this.msg = msg;
    }

    public XxlReturn(int code, String msg, T content) {
        this.code = code;
        this.msg = msg;
        this.content = content;
    }

    public static XxlReturn<Void> success() {
        return new XxlReturn<>(SUCCESS_CODE, null);
    }

    public static XxlReturn<Void> fail(String msg) {
        return new XxlReturn<>(FAIL_CODE, msg);
    }

    @JsonIgnore
    public boolean isSuccess() {
        return code == SUCCESS_CODE;
    }

    public int getCode() {
        return code;
    }

    public void setCode(int code) {
        this.code = code;
    }

    public String getMsg() {
        return msg;
    }

    public void setMsg(String msg) {
        this.msg = msg;
    }

    public T getContent() {
        return content;
    }

    public void setContent(T content) {
        this.content = content;
    }
}
