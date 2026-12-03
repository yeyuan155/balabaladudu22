package com.tablehub.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private String storageRoot = "./storage";
    private int maxRowsPerSheet = 200000;
    private int searchCandidateLimit = 3000;
    private boolean openWithSystem = true;
    private int searchLogKeepDays = 90;
    private boolean singleInstanceLock = true;
    private Ocr ocr = new Ocr();

    public String getStorageRoot() {
        return storageRoot;
    }

    public void setStorageRoot(String storageRoot) {
        this.storageRoot = storageRoot;
    }

    public int getMaxRowsPerSheet() {
        return maxRowsPerSheet;
    }

    public void setMaxRowsPerSheet(int maxRowsPerSheet) {
        this.maxRowsPerSheet = maxRowsPerSheet;
    }

    public int getSearchCandidateLimit() {
        return searchCandidateLimit;
    }

    public void setSearchCandidateLimit(int searchCandidateLimit) {
        this.searchCandidateLimit = searchCandidateLimit;
    }

    public boolean isOpenWithSystem() {
        return openWithSystem;
    }

    public void setOpenWithSystem(boolean openWithSystem) {
        this.openWithSystem = openWithSystem;
    }

    public int getSearchLogKeepDays() {
        return searchLogKeepDays;
    }

    public void setSearchLogKeepDays(int searchLogKeepDays) {
        this.searchLogKeepDays = searchLogKeepDays;
    }

    public boolean isSingleInstanceLock() {
        return singleInstanceLock;
    }

    public void setSingleInstanceLock(boolean singleInstanceLock) {
        this.singleInstanceLock = singleInstanceLock;
    }

    public Ocr getOcr() {
        return ocr;
    }
    public void setOcr(Ocr ocr) {
        this.ocr = ocr;
    }

    public static class Ocr {
        private String endpoint = "";
        private int timeoutSeconds = 30;

        public String getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        public int getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public void setTimeoutSeconds(int timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
        }
    }
}
