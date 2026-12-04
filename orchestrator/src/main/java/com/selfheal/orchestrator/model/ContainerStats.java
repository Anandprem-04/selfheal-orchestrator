package com.selfheal.orchestrator.model;

/**
 * One CPU and memory reading of a container.
 *
 * @param cpuPercent       CPU use; 100 means one full core
 * @param memoryBytes      memory in use, without the file cache
 * @param memoryLimitBytes the container's limit, or the server's memory when there is none
 */
public record ContainerStats(double cpuPercent, long memoryBytes, long memoryLimitBytes) {

    public double memoryMb() {
        return memoryBytes / (1024.0 * 1024.0);
    }
}
