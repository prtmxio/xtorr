import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.TreeMap;
import java.util.List;
import java.util.Arrays;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import com.google.gson.Gson;
import java.net.URLEncoder;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;


public class Main {
    private static final Gson gson = new Gson();
    
    private static class DecodeResult {
        final Object value;
        final int length;
        DecodeResult(Object value, int length) {
            this.value = value;
            this.length = length;
        }
    }
    
    // New context-aware decode result for bytes
    private static class ByteDecodeResult {
        final Object value;
        final int length;
        
        ByteDecodeResult(Object value, int length) {
            this.value = value;
            this.length = length;
        }
    }
    
    public static void main(String[] args) {
        String command = args[0];
        if ("decode".equals(command)) {
            String bencodedValue = args[1];
            try {
                Object decoded = decodeBencode(bencodedValue);
                System.out.println(gson.toJson(decoded));
            } catch (RuntimeException e) {
                System.out.println(e.getMessage());
            }
        } else if ("info".equals(command)) {
            String filename = args[1];
            try {
                byte[] torrentData = readTorrentFile(filename);
                Object decoded = decodeBencodeBytes(torrentData);
                
                @SuppressWarnings("unchecked")
                LinkedHashMap<String, Object> torrent = (LinkedHashMap<String, Object>) decoded;
                
                String announce = (String) torrent.get("announce");
                @SuppressWarnings("unchecked")
                LinkedHashMap<String, Object> info = (LinkedHashMap<String, Object>) torrent.get("info");
                Long length = (Long) info.get("length");
                
                // Calculate info hash
                byte[] infoBencoded = encodeToBencode(info);
                String infoHash = calculateSHA1(infoBencoded);
                // Extract piece information
                Long pieceLength = (Long) info.get("piece length");
                byte[] piecesBytes = (byte[]) info.get("pieces");
                
                System.out.println("Tracker URL: " + announce);
                System.out.println("Length: " + length);
                System.out.println("Info Hash: " + infoHash);
                System.out.println("Piece Length: " + pieceLength);
                System.out.println("Piece Hashes:");
                
                // Process piece hashes
                String[] pieceHashes = extractPieceHashes(piecesBytes);
                for (String hash : pieceHashes) {
                    System.out.println(hash);
                }
            } catch (RuntimeException e) {
                System.out.println(e.getMessage());
            }
        } else if ("peers".equals(command)) {
            String filename = args[1];
            try {
                discoverPeers(filename);
            } catch (RuntimeException e) {
                System.out.println(e.getMessage());
            }
        } else if ("handshake".equals(command)) {
            String filename = args[1];
            String peerAddress = args[2];
            try {
                doHandshake(filename, peerAddress);
            } catch (RuntimeException e) {
                System.out.println(e.getMessage());
            }
        } else if ("download_piece".equals(command)) {
            // Expected usage: ./your_program.sh download_piece -o <output_file> <torrent_file> <piece_index>
            String outputFile = args[2];
            String torrentFile = args[3];
            int pieceIndex = Integer.parseInt(args[4]);
            try {
                downloadPiece(outputFile, torrentFile, pieceIndex);
                System.out.println("Piece " + pieceIndex + " downloaded to " + outputFile + ".");
            } catch (RuntimeException e) {
                System.out.println(e.getMessage());
            }

        } else if ("download".equals(command)) {
            String outputFile = args[2];
            String torrentFile = args[3];
            try {
                downloadFile(outputFile, torrentFile);
                System.out.println("Downloaded " + torrentFile + " to " + outputFile + ".");
            } catch (RuntimeException | InterruptedException e) {
                System.err.println("Download failed: " + e.getMessage());
            }

        } else {
            System.out.println("Unknown command: " + command);
        }
    }

    private static void downloadFile(String outputFile, String torrentFile) throws InterruptedException {
        // 1. Parse torrent file metadata
        byte[] torrentData = readTorrentFile(torrentFile);
        Object decoded = decodeBencodeBytes(torrentData);
        @SuppressWarnings("unchecked")
        LinkedHashMap<String, Object> torrent = (LinkedHashMap<String, Object>) decoded;
        @SuppressWarnings("unchecked")
        LinkedHashMap<String, Object> info = (LinkedHashMap<String, Object>) torrent.get("info");
        byte[] piecesHashes = (byte[]) info.get("pieces");
        int numPieces = piecesHashes.length / 20;
    
        // 2. Set up thread-safe data structures for workers
        ConcurrentLinkedQueue<Integer> workQueue = new ConcurrentLinkedQueue<>();
        for (int i = 0; i < numPieces; i++) {
            workQueue.add(i);
        }
        ConcurrentHashMap<Integer, byte[]> downloadedPieces = new ConcurrentHashMap<>();
    
        // 3. Discover peers and create a thread pool
        List<String> peers = discoverPeers(torrentFile);
        if (peers.isEmpty()) {
            throw new RuntimeException("No peers found to start download.");
        }
        ExecutorService executor = Executors.newFixedThreadPool(peers.size());
    
        System.out.println("Found " + peers.size() + " peers. Starting download with " + numPieces + " pieces.");
    
        // 4. Start a worker task for each peer
        for (String peerAddress : peers) {
            PeerWorker worker = new PeerWorker(peerAddress, info, workQueue, downloadedPieces);
            executor.submit(worker);
        }
    
        // 5. Wait for all pieces to be downloaded
        executor.shutdown();
        boolean finished = executor.awaitTermination(300, TimeUnit.SECONDS); // 5-minute timeout
    
        if (!finished || downloadedPieces.size() != numPieces) {
            throw new RuntimeException("Download timed out or did not complete. Got " + downloadedPieces.size() + "/" + numPieces + " pieces.");
        }
    
        // 6. Assemble the final file from the downloaded pieces
        assembleFile(outputFile, info, downloadedPieces);
    }
    
    private static void assembleFile(String outputFile, LinkedHashMap<String, Object> info, ConcurrentHashMap<Integer, byte[]> downloadedPieces) {
        try (ByteArrayOutputStream fileBytes = new ByteArrayOutputStream()) {
            for (int i = 0; i < downloadedPieces.size(); i++) {
                fileBytes.write(downloadedPieces.get(i));
            }
            Files.write(Paths.get(outputFile), fileBytes.toByteArray());
        } catch (IOException e) {
            throw new RuntimeException("Failed to write final file: " + e.getMessage());
        }
    }

    private static void doHandshake(String filename, String peerAddress) {
        try {
            // 1. Get the info hash from the torrent file
            byte[] torrentData = readTorrentFile(filename);
            Object decoded = decodeBencodeBytes(torrentData);
            
            @SuppressWarnings("unchecked")
            LinkedHashMap<String, Object> torrent = (LinkedHashMap<String, Object>) decoded;
            
            @SuppressWarnings("unchecked")
            LinkedHashMap<String, Object> info = (LinkedHashMap<String, Object>) torrent.get("info");
            
            byte[] infoBencoded = encodeToBencode(info);
            byte[] infoHash = calculateSHA1Bytes(infoBencoded);
            
            // 2. Generate a random 20-byte peer ID for ourselves
            SecureRandom random = new SecureRandom();
            byte[] myPeerId = new byte[20];
            random.nextBytes(myPeerId);
            
            // 3. Split peer address into IP and Port
            String[] parts = peerAddress.split(":");
            String peerIp = parts[0];
            int peerPort = Integer.parseInt(parts[1]);
            
            // 4. Open a TCP connection to the peer
            // Using try-with-resources to ensure the socket is closed automatically
            try (java.net.Socket socket = new java.net.Socket(peerIp, peerPort)) {
                socket.setSoTimeout(5000); // Set a 5-second timeout
                
                java.io.OutputStream outputStream = socket.getOutputStream();
                java.io.InputStream inputStream = socket.getInputStream();
                
                // 5. Construct and send the handshake message
                ByteArrayOutputStream handshakeMessage = new ByteArrayOutputStream();
                handshakeMessage.write((byte) 19); // Protocol string length
                handshakeMessage.write("BitTorrent protocol".getBytes(StandardCharsets.ISO_8859_1));
                handshakeMessage.write(new byte[8]); // 8 reserved bytes
                handshakeMessage.write(infoHash);
                handshakeMessage.write(myPeerId);
                
                outputStream.write(handshakeMessage.toByteArray());
                
                // 6. Receive the peer's handshake response (should be 68 bytes)
                byte[] response = new byte[68];
                int bytesRead = inputStream.read(response);
                
                if (bytesRead != 68) {
                    throw new RuntimeException("Handshake response was not 68 bytes. Received: " + bytesRead);
                }
                
                // 7. Extract the peer's ID from the response
                // The peer's ID is the last 20 bytes of the 68-byte message.
                byte[] receivedPeerId = Arrays.copyOfRange(response, 48, 68);
                
                // 8. Print the peer ID in hexadecimal format
                System.out.println("Peer ID: " + bytesToHex(receivedPeerId));
            }
            
        } catch (Exception e) {
            throw new RuntimeException("Handshake failed: " + e.getMessage(), e);
        }
    }


    private static List<String> discoverPeers(String filename) {
        try {
            byte[] torrentData = readTorrentFile(filename);
            Object decoded = decodeBencodeBytes(torrentData);
            
            @SuppressWarnings("unchecked")
            LinkedHashMap<String, Object> torrent = (LinkedHashMap<String, Object>) decoded;
            String announce = (String) torrent.get("announce");
            
            @SuppressWarnings("unchecked")
            LinkedHashMap<String, Object> info = (LinkedHashMap<String, Object>) torrent.get("info");
            Long length = (Long) info.get("length");
            
            // Calculate info hash (raw bytes, not hex)
            byte[] infoBencoded = encodeToBencode(info);
            byte[] infoHashBytes = calculateSHA1Bytes(infoBencoded);
            
            // Make tracker request
            byte[] peersResponse = makeTrackerRequest(announce, infoHashBytes, length);
            return parsePeersResponse(peersResponse);
            
        } catch (Exception e) {
            throw new RuntimeException("Error discovering peers: " + e.getMessage());
        }
    }
    
    private static byte[] makeTrackerRequest(String trackerUrl, byte[] infoHash, Long fileLength) throws Exception {        // URL encode the info hash (20 raw bytes)
        String infoHashEncoded = urlEncodeBytes(infoHash);
        
        // Generate a simple peer ID (20 bytes)
        String peerId = "00112233445566778899"; // Exactly 20 characters
        
        // Build the query string
        StringBuilder queryParams = new StringBuilder();
        queryParams.append("info_hash=").append(infoHashEncoded);
        queryParams.append("&peer_id=").append(URLEncoder.encode(peerId, StandardCharsets.UTF_8));
        queryParams.append("&port=6881");
        queryParams.append("&uploaded=0");
        queryParams.append("&downloaded=0");
        queryParams.append("&left=").append(fileLength);
        queryParams.append("&compact=1");
        
        String fullUrl = trackerUrl + "?" + queryParams.toString();
        
        // Make HTTP GET request
        URL url = new URL(fullUrl);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("GET");
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(10000);
        
        int responseCode = connection.getResponseCode();
        if (responseCode != 200) {
            throw new RuntimeException("Tracker request failed with response code: " + responseCode);
        }
        
        // Read response as bytes and return them directly
        return connection.getInputStream().readAllBytes();
    }

    private static void downloadPiece(String outputFile, String torrentFile, int pieceIndex) {
        // 1. Get torrent metadata
        byte[] torrentData = readTorrentFile(torrentFile);
        Object decoded = decodeBencodeBytes(torrentData);
        @SuppressWarnings("unchecked")
        LinkedHashMap<String, Object> torrent = (LinkedHashMap<String, Object>) decoded;
        @SuppressWarnings("unchecked")
        LinkedHashMap<String, Object> info = (LinkedHashMap<String, Object>) torrent.get("info");
        
        Long pieceLength = (Long) info.get("piece length");
        Long totalLength = (Long) info.get("length");
        byte[] piecesHashes = (byte[]) info.get("pieces");
        byte[] expectedPieceHash = Arrays.copyOfRange(piecesHashes, pieceIndex * 20, (pieceIndex + 1) * 20);
    
        // 2. Discover peers
        List<String> peers = discoverPeers(torrentFile);
        if (peers.isEmpty()) {
            throw new RuntimeException("No peers found.");
        }
        String peerAddress = peers.get(0); // Connect to the first peer
        String[] parts = peerAddress.split(":");
        String peerIp = parts[0];
        int peerPort = Integer.parseInt(parts[1]);
        
        try (java.net.Socket socket = new java.net.Socket(peerIp, peerPort)) {
            socket.setSoTimeout(10000); // 10-second timeout
    
            // 3. Perform handshake (reusing logic from the handshake stage)
            byte[] infoBencoded = encodeToBencode(info);
            byte[] infoHash = calculateSHA1Bytes(infoBencoded);
            byte[] myPeerId = "00112233445566778899".getBytes();
    
            DataOutputStream outputStream = new DataOutputStream(socket.getOutputStream());
            DataInputStream inputStream = new DataInputStream(socket.getInputStream());
    
            ByteArrayOutputStream handshakeMessage = new ByteArrayOutputStream();
            handshakeMessage.write((byte) 19);
            handshakeMessage.write("BitTorrent protocol".getBytes());
            handshakeMessage.write(new byte[8]);
            handshakeMessage.write(infoHash);
            handshakeMessage.write(myPeerId);
            outputStream.write(handshakeMessage.toByteArray());
            
            byte[] handshakeResponse = new byte[68];
            inputStream.readFully(handshakeResponse);
    
            // 4. Exchange peer messages
            // Wait for Bitfield message
            int msgLength = inputStream.readInt();
            byte msgId = inputStream.readByte();
            if (msgId == 5) { // Bitfield
                inputStream.readNBytes(msgLength - 1); // Ignore payload
            } else {
                throw new RuntimeException("Expected bitfield message (id 5), but got " + msgId);
            }
    
            // Send Interested message
            outputStream.writeInt(1);
            outputStream.writeByte(2);
    
            // Wait for Unchoke message
            msgLength = inputStream.readInt();
            msgId = inputStream.readByte();
            if (msgId != 1) { // Unchoke
                throw new RuntimeException("Expected unchoke message (id 1), but got " + msgId);
            }
    
            // 5. Request and download blocks for the piece
            int BLOCK_SIZE = 16 * 1024; // 16 KiB
            long pieceSize = Math.min(pieceLength, totalLength - ((long)pieceIndex * pieceLength));
            int numBlocks = (int) Math.ceil((double) pieceSize / BLOCK_SIZE);
            ByteArrayOutputStream pieceData = new ByteArrayOutputStream();
    
            for (int i = 0; i < numBlocks; i++) {
                int blockOffset = i * BLOCK_SIZE;
                int blockSize = (int) Math.min(BLOCK_SIZE, pieceSize - blockOffset);
    
                // Send Request message
                outputStream.writeInt(13); // length prefix
                outputStream.writeByte(6); // id
                outputStream.writeInt(pieceIndex);
                outputStream.writeInt(blockOffset);
                outputStream.writeInt(blockSize);
    
                // Receive Piece message
                int pieceMsgLength = inputStream.readInt();
                byte pieceMsgId = inputStream.readByte();
                if (pieceMsgId != 7) {
                    throw new RuntimeException("Expected piece message (id 7), but got " + pieceMsgId);
                }
                int receivedPieceIndex = inputStream.readInt();
                int receivedBlockOffset = inputStream.readInt();
    
                byte[] blockData = new byte[pieceMsgLength - 9];
                inputStream.readFully(blockData);
                pieceData.write(blockData);
            }
    
            byte[] downloadedPiece = pieceData.toByteArray();
            
            // 6. Verify piece hash
            byte[] actualPieceHash = calculateSHA1Bytes(downloadedPiece);
            if (!Arrays.equals(actualPieceHash, expectedPieceHash)) {
                throw new RuntimeException("Piece hash mismatch.");
            }
            
            // 7. Save piece to file
            Files.write(Paths.get(outputFile), downloadedPiece);
    
        } catch (IOException e) {
            throw new RuntimeException("Failed to download piece: " + e.getMessage(), e);
        }
    }
    
    private static List<String> parsePeersResponse(byte[] responseBytes) {
        List<String> peers = new ArrayList<>();
        try {
            // Parse bencoded response using the byte-aware decoder
            Object decoded = decodeBencodeBytes(responseBytes);
            
            @SuppressWarnings("unchecked")
            LinkedHashMap<String, Object> trackerResponse = (LinkedHashMap<String, Object>) decoded;
    
            // NEW: Check for a tracker error message first!
            if (trackerResponse.containsKey("failure reason")) {
                String reason = (String) trackerResponse.get("failure reason");
                throw new RuntimeException("Tracker returned an error: " + reason);
            }
            
            // The "peers" value is now correctly decoded as a byte array
            byte[] peersBytes = (byte[]) trackerResponse.get("peers");
            if (peersBytes == null) {
                // This now more accurately means there are simply no peers.
                System.out.println("No peers found. The torrent may be inactive.");
                return peers; 
            }
            
            // Parse compact peer format (6 bytes per peer: 4 bytes IP + 2 bytes port)
            for (int i = 0; i < peersBytes.length; i += 6) {
                if (i + 5 < peersBytes.length) {
                    // Extract IP address (4 bytes)
                    int ip1 = peersBytes[i] & 0xFF;
                    int ip2 = peersBytes[i + 1] & 0xFF;
                    int ip3 = peersBytes[i + 2] & 0xFF;
                    int ip4 = peersBytes[i + 3] & 0xFF;
                    
                    // Extract port (2 bytes, big-endian)
                    int port = ((peersBytes[i + 4] & 0xFF) << 8) | (peersBytes[i + 5] & 0xFF);
                    System.out.println(ip1 + "." + ip2 + "." + ip3 + "." + ip4 + ":" + port);
                    peers.add(ip1 + "." + ip2 + "." + ip3 + "." + ip4 + ":" + port);
                    
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("Error parsing peers response: " + e.getMessage());
        }
        return peers;
    }
    
    // Helper method to URL encode raw bytes (for info hash)
    private static String urlEncodeBytes(byte[] bytes) {
        StringBuilder encoded = new StringBuilder();
        for (byte b : bytes) {
            int unsignedByte = b & 0xFF;
            if ((unsignedByte >= 'A' && unsignedByte <= 'Z') ||
                (unsignedByte >= 'a' && unsignedByte <= 'z') ||
                (unsignedByte >= '0' && unsignedByte <= '9') ||
                unsignedByte == '-' || unsignedByte == '_' || 
                unsignedByte == '.' || unsignedByte == '~') {
                encoded.append((char) unsignedByte);
            } else {
                encoded.append(String.format("%%%02X", unsignedByte));
            }
        }
        return encoded.toString();
    }
    
    // Add this method to calculate SHA-1 as raw bytes (not hex)
    private static byte[] calculateSHA1Bytes(byte[] data) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            return sha1.digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-1 algorithm not available: " + e.getMessage());
        }
    }

    private static String[] extractPieceHashes(byte[] piecesBytes) {
        // Each SHA-1 hash is 20 bytes
        int hashLength = 20;
        int numPieces = piecesBytes.length / hashLength;
        String[] hashes = new String[numPieces];
        
        for (int i = 0; i < numPieces; i++) {
            int startIndex = i * hashLength;
            byte[] singleHash = Arrays.copyOfRange(piecesBytes, startIndex, startIndex + hashLength);
            hashes[i] = bytesToHex(singleHash);
        }
        
        return hashes;
    }
    
    // Original string-based methods (unchanged)
    static Object decodeBencode(String bencodedString) {
        DecodeResult result = decodeRecursive(bencodedString);
        if (result.length != bencodedString.length()) {
            throw new RuntimeException("Invalid bencoded string with trailing characters");
        }
        return result.value;
    }
    
    private static DecodeResult decodeRecursive(String bencodedString) {
        if (Character.isDigit(bencodedString.charAt(0))) {
            int firstColonIndex = bencodedString.indexOf(':');
            int length = Integer.parseInt(bencodedString.substring(0, firstColonIndex));
            String value = bencodedString.substring(firstColonIndex + 1, firstColonIndex + 1 + length);
            int consumedLength = firstColonIndex + 1 + length;
            return new DecodeResult(value, consumedLength);
        }
        else if (bencodedString.charAt(0) == 'i') {
            int endIndex = bencodedString.indexOf('e');
            String numberAsString = bencodedString.substring(1, endIndex);
            Long value = Long.parseLong(numberAsString);
            int consumedLength = endIndex + 1;
            return new DecodeResult(value, consumedLength);
        }
        else if (bencodedString.charAt(0) == 'l') {
            List<Object> elements = new ArrayList<>();
            int currentIndex = 1;
            while (bencodedString.charAt(currentIndex) != 'e') {
                String remaining = bencodedString.substring(currentIndex);
                DecodeResult result = decodeRecursive(remaining);
                elements.add(result.value);
                currentIndex += result.length;
            }
            int consumedLength = currentIndex + 1;
            return new DecodeResult(elements, consumedLength);
        }
        else if(bencodedString.charAt(0) == 'd'){
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            int currentIndex = 1;
            while (bencodedString.charAt(currentIndex) != 'e') {
                DecodeResult key = decodeRecursive(bencodedString.substring(currentIndex));
                currentIndex += key.length;
                DecodeResult value = decodeRecursive(bencodedString.substring(currentIndex));
                currentIndex += value.length;
                map.put((String) key.value, value.value);
            }
            int consumedLength = currentIndex + 1;
            return new DecodeResult(map, consumedLength);
        }
        else {
            throw new RuntimeException("Unsupported bencode format");
        }
    }
    
    // file_reader
    private static byte[] readTorrentFile(String filename) {
        try {
            return Files.readAllBytes(Paths.get(filename));
        } catch (Exception e) {
            throw new RuntimeException("Error reading file: " + e.getMessage());
        }
    }
    

    static Object decodeBencodeBytes(byte[] bencodedBytes) {
        ByteDecodeResult result = decodeRecursiveBytes(bencodedBytes, 0, null, false);
        if (result.length != bencodedBytes.length) {
            throw new RuntimeException("Invalid bencoded data with trailing bytes");
        }
        return result.value;
    }
    
    private static ByteDecodeResult decodeRecursiveBytes(byte[] data, int offset, String currentKey, boolean inInfoDict) {
        if (Character.isDigit((char) data[offset])) {
            // Handle string: find the colon
            int colonIndex = -1;
            for (int i = offset; i < data.length; i++) {
                if (data[i] == ':') {
                    colonIndex = i;
                    break;
                }
            }
            
            // Parse length
            String lengthStr = new String(data, offset, colonIndex - offset);
            int length = Integer.parseInt(lengthStr);
            
            if (("pieces".equals(currentKey) && inInfoDict) || "peers".equals(currentKey)) {
                byte[] value = Arrays.copyOfRange(data, colonIndex + 1, colonIndex + 1 + length);
                int consumedLength = (colonIndex - offset) + 1 + length;
                return new ByteDecodeResult(value, consumedLength);
            } else {
                // Convert to string for other fields
                String value = new String(data, colonIndex + 1, length);
                int consumedLength = (colonIndex - offset) + 1 + length;
                return new ByteDecodeResult(value, consumedLength);
            }
        }
        else if (data[offset] == 'i') {
            int endIndex = -1;
            for (int i = offset + 1; i < data.length; i++) {
                if (data[i] == 'e') {
                    endIndex = i;
                    break;
                }
            }
            
            String numberStr = new String(data, offset + 1, endIndex - offset - 1);
            Long value = Long.parseLong(numberStr);
            int consumedLength = endIndex - offset + 1;
            
            return new ByteDecodeResult(value, consumedLength);
        }
        else if (data[offset] == 'l') {
            // Handle list
            List<Object> elements = new ArrayList<>();
            int currentOffset = offset + 1;
            
            while (data[currentOffset] != 'e') {
                ByteDecodeResult result = decodeRecursiveBytes(data, currentOffset, null, inInfoDict);
                elements.add(result.value);
                currentOffset += result.length;
            }
            
            int consumedLength = currentOffset - offset + 1;
            return new ByteDecodeResult(elements, consumedLength);
        }
        else if (data[offset] == 'd') {
            // Handle dictionary
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            int currentOffset = offset + 1;
            
            // FIXED: Check if this is the info dictionary
            boolean isInfoDict = inInfoDict || (currentKey != null && "info".equals(currentKey));
            
            while (data[currentOffset] != 'e') {
                ByteDecodeResult key = decodeRecursiveBytes(data, currentOffset, null, false);
                currentOffset += key.length;
                
                String keyStr = (String) key.value;
                ByteDecodeResult value = decodeRecursiveBytes(data, currentOffset, keyStr, isInfoDict);
                currentOffset += value.length;
                
                map.put(keyStr, value.value);
            }
            
            int consumedLength = currentOffset - offset + 1;
            return new ByteDecodeResult(map, consumedLength);
        }
        else {
            throw new RuntimeException("Unsupported bencode format");
        }
    }
    
    static byte[] encodeToBencode(Object obj) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            encodeToStream(obj, baos);
            return baos.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException("Error encoding to bencode: " + e.getMessage());
        }
    }
    
    private static void encodeToStream(Object obj, ByteArrayOutputStream stream) throws IOException {
        if (obj instanceof String) {
            // Encode string as "length:content"
            String str = (String) obj;
            byte[] strBytes = str.getBytes();
            String lengthPrefix = strBytes.length + ":";
            stream.write(lengthPrefix.getBytes());
            stream.write(strBytes);
            
        } else if (obj instanceof byte[]) {
            byte[] bytes = (byte[]) obj;
            String lengthPrefix = bytes.length + ":";
            stream.write(lengthPrefix.getBytes());
            stream.write(bytes);
            
        } else if (obj instanceof Long) {
            Long num = (Long) obj;
            String encoded = "i" + num.toString() + "e";
            stream.write(encoded.getBytes());
            
        } else if (obj instanceof List) {
            stream.write('l');
            @SuppressWarnings("unchecked")
            List<Object> list = (List<Object>) obj;
            for (Object element : list) {
                encodeToStream(element, stream);
            }
            stream.write('e');
            
        } else if (obj instanceof LinkedHashMap) {
            stream.write('d');
            @SuppressWarnings("unchecked")
            LinkedHashMap<String, Object> map = (LinkedHashMap<String, Object>) obj;
            
            TreeMap<String, Object> sortedMap = new TreeMap<>(map);
            
            for (String key : sortedMap.keySet()) {
                encodeToStream(key, stream);  // Encode key (always a string)
                encodeToStream(sortedMap.get(key), stream);  // Encode value
            }
            stream.write('e');
            
        } else {
            throw new RuntimeException("Unsupported type for bencode encoding: " + obj.getClass());
        }
    }
    
    // SHA-1 calculation method
    private static String calculateSHA1(byte[] data) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] hashBytes = sha1.digest(data);
            return bytesToHex(hashBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-1 algorithm not available: " + e.getMessage());
        }
    }
    
    // Hex conversion helper
    private static String bytesToHex(byte[] bytes) {
        StringBuilder hexString = new StringBuilder();
        for (byte b : bytes) {
            String hex = String.format("%02x", b & 0xFF);
            hexString.append(hex);
        }
        return hexString.toString();
    }

    static class PeerWorker implements Runnable {
        private final String peerAddress;
        private final LinkedHashMap<String, Object> info;
        private final ConcurrentLinkedQueue<Integer> workQueue;
        private final ConcurrentHashMap<Integer, byte[]> downloadedPieces;
    
        public PeerWorker(String peerAddress, LinkedHashMap<String, Object> info, ConcurrentLinkedQueue<Integer> workQueue, ConcurrentHashMap<Integer, byte[]> downloadedPieces) {
            this.peerAddress = peerAddress;
            this.info = info;
            this.workQueue = workQueue;
            this.downloadedPieces = downloadedPieces;
        }
    
        @Override
        public void run() {
            String[] parts = peerAddress.split(":");
            String peerIp = parts[0];
            int peerPort = Integer.parseInt(parts[1]);
    
            try (java.net.Socket socket = new java.net.Socket(peerIp, peerPort)) {
                socket.setSoTimeout(15000); // 15-second network timeout
    
                DataOutputStream outputStream = new DataOutputStream(socket.getOutputStream());
                DataInputStream inputStream = new DataInputStream(socket.getInputStream());
    
                // 1. Handshake with the peer
                performHandshake(outputStream, inputStream, info);
                
                // 2. Exchange initial messages
                receiveBitfield(inputStream);
                sendInterested(outputStream);
                receiveUnchoke(inputStream);
    
                // 3. Main loop: pull pieces from the queue and download
                Integer pieceIndex;
                while ((pieceIndex = workQueue.poll()) != null) {
                    try {
                        byte[] pieceData = downloadPieceFromPeer(inputStream, outputStream, pieceIndex, info);
                        downloadedPieces.put(pieceIndex, pieceData);
                        System.out.println("Piece " + pieceIndex + " downloaded from " + peerAddress);
                    } catch (Exception e) {
                        System.err.println("Failed to download piece " + pieceIndex + " from " + peerAddress + ". Returning to queue.");
                        workQueue.add(pieceIndex); // Return piece to queue on failure
                        return; // End this worker's session.
                    }
                }
            } catch (IOException e) {
                // Network errors are expected. The piece will be picked up by another worker.
            }
        }
    
        private void performHandshake(DataOutputStream out, DataInputStream in, LinkedHashMap<String, Object> info) throws IOException {
            byte[] infoBencoded = encodeToBencode(info);
            byte[] infoHash = calculateSHA1Bytes(infoBencoded);
            byte[] myPeerId = "00112233445566778899".getBytes();
    
            ByteArrayOutputStream handshake = new ByteArrayOutputStream();
            handshake.write(19);
            handshake.write("BitTorrent protocol".getBytes());
            handshake.write(new byte[8]);
            handshake.write(infoHash);
            handshake.write(myPeerId);
            out.write(handshake.toByteArray());
    
            byte[] handshakeResponse = new byte[68];
            in.readFully(handshakeResponse);
        }
        
        private void receiveBitfield(DataInputStream in) throws IOException {
            int msgLength = in.readInt();
            byte msgId = in.readByte();
            if (msgId == 5) {
                in.readNBytes(msgLength - 1);
            } else {
                throw new IOException("Expected bitfield message (id 5), but got " + msgId);
            }
        }
    
        private void sendInterested(DataOutputStream out) throws IOException {
            out.writeInt(1);
            out.writeByte(2);
        }
        
        private void receiveUnchoke(DataInputStream in) throws IOException {
            int msgLength = in.readInt();
            byte msgId = in.readByte();
            if (msgId != 1) {
                throw new IOException("Expected unchoke message (id 1), but got " + msgId);
            }
        }
    
        private byte[] downloadPieceFromPeer(DataInputStream in, DataOutputStream out, int pieceIndex, LinkedHashMap<String, Object> info) throws IOException {
            long pieceLength = (long) info.get("piece length");
            long totalLength = (long) info.get("length");
            byte[] piecesHashes = (byte[]) info.get("pieces");
    
            long pieceSize = Math.min(pieceLength, totalLength - (pieceIndex * pieceLength));
            final int BLOCK_SIZE = 16 * 1024;
            ByteArrayOutputStream pieceBuffer = new ByteArrayOutputStream();
    
            for (int offset = 0; offset < pieceSize; offset += BLOCK_SIZE) {
                int blockSize = (int) Math.min(BLOCK_SIZE, pieceSize - offset);
    
                out.writeInt(13); // Request message length
                out.writeByte(6);   // Message ID: request
                out.writeInt(pieceIndex);
                out.writeInt(offset);
                out.writeInt(blockSize);
    
                int msgLength = in.readInt();
                byte msgId = in.readByte();
                if (msgId != 7) throw new IOException("Expected piece message (id 7), but got " + msgId);
                
                in.readInt(); // piece index
                in.readInt(); // begin offset
                byte[] blockData = new byte[msgLength - 9];
                in.readFully(blockData);
                pieceBuffer.write(blockData);
            }
    
            byte[] downloadedData = pieceBuffer.toByteArray();
            byte[] expectedHash = Arrays.copyOfRange(piecesHashes, pieceIndex * 20, (pieceIndex + 1) * 20);
            byte[] actualHash = calculateSHA1Bytes(downloadedData);
    
            if (!Arrays.equals(expectedHash, actualHash)) {
                throw new IOException("Piece " + pieceIndex + " hash mismatch.");
            }
            return downloadedData;
        }
    }


}