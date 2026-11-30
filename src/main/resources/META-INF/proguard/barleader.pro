# Read by R8 and ProGuard from the jar on Android, where java.desktop does not exist.
# Only the BufferedImage and Graphics2D overloads touch these classes; the byte[]
# luminance reader and the QR encoder do not, and R8 removes what an app never calls.
-dontwarn java.awt.**
-dontwarn javax.imageio.**
