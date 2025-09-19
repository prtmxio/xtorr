# XTorr: A Multi-Threaded BitTorrent Client

A high-performance BitTorrent client built from the ground up in Java. **XTorr** implements the core BitTorrent protocol to download files concurrently from multiple peers, featuring a fault-tolerant, multi-threaded architecture.

## Description

A custom BitTorrent client in Java, built from scratch. It handles raw P2P messaging, Bencode parsing, and SHA-1 piece validation for concurrent, fault-tolerant downloads using a multi-threaded engine.

## Features

*   **Multi-Threaded Downloading**: Leverages a thread pool to download pieces concurrently from multiple peers for maximum speed.
*   **Full Protocol Implementation**: Handles tracker communication, peer handshakes, and all essential peer-wire protocol messages (Choke, Unchoke, Interested, Request, Piece).
*   **Data Integrity**: Ensures download correctness by validating the SHA-1 hash of every piece against the torrent's metadata.
*   **Fault Tolerance**: Failed piece downloads are automatically re-queued and attempted with different peers, ensuring a resilient download process.
*   **Bencode Parser**: Includes a custom-built, byte-aware parser for decoding `.torrent` files and tracker responses.
*   **Pure Java & Maven**: Built entirely in Java with a standard Maven project structure, requiring no external networking libraries.

## Prerequisites

*   **Java Development Kit (JDK)**: Version 17 or higher.
*   **Apache Maven**: Required to build the project and manage dependencies.

## Getting Started

1.  **Clone the Repository**

    ```
    git clone https://github.com/prtmxio/xTorr.git
    cd xTorr
    ```

2.  **Build the Project**

    The project uses a simple shell script to handle the Maven build process.

    ```
    # This will compile the source and create an executable JAR
    ./torr.sh
    ```

    *Behind the scenes, this script runs `mvn package` to create `xTorr.jar` in the `/tmp/xTorr/` directory.*

3.  **Run Commands**

    The `torr.sh` script acts as the main entry point for all client operations.

    *   **Get Torrent Info**:
        ```
        ./torr.sh info sample.torrent
        ```

    *   **Discover Peers**:
        ```
        ./torr.sh peers sample.torrent
        ```

    *   **Download a Single Piece**:
        ```
        # Usage: ./torr.sh download_piece -o <output_file> <torrent_file> <piece_index>
        ./torr.sh download_piece -o /tmp/piece_0 sample.torrent 0
        ```

    *   **Download the Full File**:
        ```
        # Usage: ./torr.sh download -o <output_file> <torrent_file>
        ./torr.sh download -o downloaded_file.zip sample.torrent
        ```

## Project Structure

```
xTorr/
├── pom.xml # Maven project configuration
├── torr.sh # Main execution script
├── src/ # Source code
│ └── main/
│   └── java/
│     └── Main.java # Main application and command router
│ 
└── sample.torrent # An example torrent file
```

## How It Works

1.  **Decoding**: The client starts by parsing the `.torrent` file using a custom **Bencode decoder** to extract metadata, including the list of tracker URLs and SHA-1 hashes for each piece.
2.  **Tracker Communication**: It sends an HTTP GET request to a tracker to retrieve a list of peers (IP addresses and ports) currently sharing the file.
3.  **Peer Connection**: For each peer, the client initiates a TCP connection and performs the **BitTorrent handshake** to validate the `info_hash` and establish a session.
4.  **Concurrent Downloading**: A `PeerWorker` thread is assigned to each connected peer. These workers operate in parallel:
    *   They exchange `interested` and `unchoke` messages to begin the download process.
    *   They pull piece indices from a shared, thread-safe queue.
    *   They request file data in **16KB blocks** and assemble them.
5.  **Verification and Assembly**: Once a piece is downloaded, its SHA-1 hash is immediately verified. Verified pieces are stored in a thread-safe map. After all pieces are complete, they are assembled in the correct order to form the final file.

## License

This project is licensed under the MIT License - see the `LICENSE` file for details.

## Acknowledgments

*   This project was built as part of the "Build your own BitTorrent client" challenge on CodeCrafters.
*   Inspired by the technical details outlined in the original BitTorrent Protocol Specification (BEP-0003).
