package io.github.futpib.iroh_adb;

interface IModemHelper {
    String execute(String action, String configuration) = 1;
    void destroy() = 16777114;
}
