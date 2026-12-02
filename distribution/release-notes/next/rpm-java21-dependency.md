---
type: fix
area: Configuration and Distribution
---
- RPM package: installing Membrane on RHEL 8 and compatible systems no longer installs Java 8 (`java-1.8.0-openjdk-headless`). The package now depends on Java 21 or newer. Before, it required `java-headless >= 21`, which on these systems only Java 8 provides, so dnf installed Java 8 even when Java 21 was already present. Java 8 stays installed when an existing installation is updated; `dnf autoremove` removes it.
