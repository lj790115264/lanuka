package com.lanuka.devhelper.job;

/**
 * Wire-compatible replica of xxl-job 2.3.0 com.xxl.job.core.biz.model.HandleCallbackParam.
 * Note the protocol field is misspelled "logDateTim" upstream (no trailing "e");
 * keep the exact spelling so Jackson maps it.
 */
public class CallbackParam {

    private long logId;
    private long logDateTim;
    private int handleCode;
    private String handleMsg;

    public long getLogId() {
        return logId;
    }

    public void setLogId(long logId) {
        this.logId = logId;
    }

    public long getLogDateTim() {
        return logDateTim;
    }

    public void setLogDateTim(long logDateTim) {
        this.logDateTim = logDateTim;
    }

    public int getHandleCode() {
        return handleCode;
    }

    public void setHandleCode(int handleCode) {
        this.handleCode = handleCode;
    }

    public String getHandleMsg() {
        return handleMsg;
    }

    public void setHandleMsg(String handleMsg) {
        this.handleMsg = handleMsg;
    }
}
