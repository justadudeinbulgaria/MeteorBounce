import subprocess
import sys
import time

def main():
    print("[*] Launching Java Minecraft Client...")
    # Launch Java in the background
    java_process = subprocess.Popen(["./launch_test.sh", "--skip-build"])

    try:
        # Here is where your "main script" logic goes
        print("[*] Main script running. Waiting for Java to exit...")
        
        # Keep the script alive as long as Java is running
        while java_process.poll() is None:
            time.sleep(1)
            
        print(f"[*] Java exited with code {java_process.returncode}. Main script exiting too.")
        sys.exit(java_process.returncode)

    except KeyboardInterrupt:
        # If the script exits (e.g. via Ctrl+C), kill Java
        print("\n[*] Main script interrupted! Killing Java client...")
        java_process.terminate()
        java_process.wait()
        print("[*] Java client terminated.")
        sys.exit(1)

if __name__ == "__main__":
    main()
