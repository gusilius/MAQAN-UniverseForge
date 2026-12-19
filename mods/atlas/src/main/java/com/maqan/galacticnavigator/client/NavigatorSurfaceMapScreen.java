package com.maqan.galacticnavigator.client;

import com.maqan.galacticnavigator.navigation.NavigatorExplorationStore;
import com.maqan.galacticnavigator.navigation.ExploredSurfaceRoutePlanner;
import com.maqan.galacticnavigator.navigation.NavigatorPlayerPosition;
import com.maqan.galacticnavigator.navigation.NavigatorPlayerPositionTracker;
import com.maqan.galacticnavigator.navigation.NavigatorWaypoint;
import com.maqan.galacticnavigator.navigation.NavigatorWaypointStore;
import com.maqan.galacticnavigator.navigation.NavigatorWorldForgeMapStore;
import com.maqan.galacticnavigator.navigation.NavigatorPlatformSelectionBridge;
import com.maqan.galacticnavigator.navigation.WorldForgeMapSnapshot;
import com.maqan.galacticnavigator.navigation.WorldForgeMapGeometry;
import com.maqan.galacticnavigator.navigation.SurfaceTerrainProjection;
import java.util.ArrayList;
import java.util.Comparator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import java.util.List;
import java.util.Map;

/** Fog-of-war map: only chunks explicitly recorded while the player occupied them are rendered. */
public final class NavigatorSurfaceMapScreen extends Screen {
    private final String dimension;
    private final Screen parent;
    private double zoom=1.0,panX,panY;
    /** Keep the complete persistent discovery atlas fitted until the user manually navigates. */
    private boolean autoFitExplored = true;
    private int lastAutoFitExploredCount = -1;
    private boolean dragging;
    private double dragX,dragY;
    private int centerChunkX,centerChunkZ;
    private int selectedSectionY;
    private boolean underground;
    private boolean terrain3D;
    private double cameraYaw=Math.toRadians(35),cameraPitch=Math.toRadians(48),terrainHeightScale=0.055;
    private boolean cameraDrag;
    private boolean dragMoved;
    private double dragStartX,dragStartY;
    private Button viewModeButton,refreshSnapshotButton,radarButton,toolsButton,dioramaButton;
    private Button layerButton,depthDownButton,depthUpButton,routeModeButton,clearRouteButton,politicalLayerButton,terrainLayerButton;
    private boolean controlsExpanded;
    /** Paradox-style edge-scroll speed: 1 slow, 2 normal, 3 fast, 4 very fast. */
    private int edgeScrollSpeed = 2;
    private static final double[] EDGE_SCROLL_STEPS = {0.0D, 3.0D, 7.0D, 13.0D, 21.0D};
    private ExploredSurfaceRoutePlanner.Mode routeMode=ExploredSurfaceRoutePlanner.Mode.WALK;
    private ExploredSurfaceRoutePlanner.Result surfaceRoute;
    private String selectedWaypointId="";
    private String selectedWorldForgeEntityId="";
    /** 0 provinces, 1 realms, 2 both, 3 political overlays hidden. */
    private int politicalLayer;
    /** 0 off, 1 biome, 2 elevation, 3 hydrography. */
    private int terrainLayer;
    private int routeStartX=Integer.MIN_VALUE,routeStartZ=Integer.MIN_VALUE;
    private enum RadarFilter { ALL, HOSTILE, PASSIVE, PLAYERS, OTHER, OFF }
    private RadarFilter radarFilter=RadarFilter.ALL;
    private static final int[] RADAR_RANGES={64,160,320,640};
    private int radarRangeIndex=1;
    private double radarRangeBlocks(){return RADAR_RANGES[radarRangeIndex];}
    private Object radarCacheLevel;
    private long radarCacheTick=Long.MIN_VALUE;
    private String radarCacheKey="";
    private List<Entity> radarCache=List.of();
    private static final int BACKGROUND=0xF0060B16;

    private record ControlBounds(int x, int y, int width) {}

    private int controlRows() { return !controlsExpanded ? 1 : width >= 1040 ? 1 : width >= 620 ? 2 : 3; }

    private int mapViewportTop() { return 74 + (controlRows() - 1) * 24; }

    private ControlBounds controlBounds(int index) {
        int[] fullX = {18, 110, 238, 306, 374, 482, 586, 744, 846};
        int[] fullW = {86, 124, 64, 64, 104, 96, 154, 94, 112};
        if (width >= 1040) return new ControlBounds(fullX[index], 48, fullW[index]);

        boolean twoRows = width >= 620;
        int[] rows = twoRows
                ? new int[]{0, 0, 0, 0, 0, 0, 1, 1, 1}
                : new int[]{0, 0, 0, 0, 1, 1, 1, 2, 2};
        int[] baseWidths = twoRows
                ? new int[]{72, 100, 50, 50, 82, 78, 130, 80, 96}
                : new int[]{60, 82, 44, 44, 70, 70, 110, 70, 82};
        int row = rows[index], count = 0, sum = 0;
        for (int i = 0; i < rows.length; i++) if (rows[i] == row) {
            count++;
            sum += baseWidths[i];
        }
        int gap = 3;
        int available = Math.max(1, width - 36 - gap * (count - 1)
                - (controlsExpanded ? 84 : 0));
        double scale = Math.min(1.0, available / (double) Math.max(1, sum));
        int x = 18;
        for (int i = 0; i < index; i++) if (rows[i] == row)
            x += Math.max(20, (int) Math.floor(baseWidths[i] * scale)) + gap;
        int buttonWidth = Math.max(20, (int) Math.floor(baseWidths[index] * scale));
        return new ControlBounds(x, 48 + row * 24, buttonWidth);
    }

    private int bottomActionWidth() {
        return width >= 440 ? 148 : Math.max(44, (width - 52) / 2);
    }

    public NavigatorSurfaceMapScreen(String dimension) { this(dimension,null); }
    public NavigatorSurfaceMapScreen(String dimension,Screen parent) {
        super(Component.literal("MAQAN · Surface Map"));
        this.parent=parent;
        this.dimension=dimension==null?"":dimension;
        NavigatorWorldForgeMapStore.reload();
        NavigatorPlayerPosition p=NavigatorPlayerPositionTracker.current();
        if(p!=null&&this.dimension.equals(p.dimensionId())){
            centerChunkX=((int)Math.floor(p.x()))>>4;
            centerChunkZ=((int)Math.floor(p.z()))>>4;
            selectedSectionY=Math.floorDiv((int)Math.floor(p.y()),16);
        }
        double[] savedViewport=NavigatorPlatformSelectionBridge.loadViewport(this.dimension);
        if(savedViewport!=null){
            zoom=Math.max(0.002,Math.min(4.0,savedViewport[2]));
            double savedChunkX=savedViewport[0]/16.0;
            double savedChunkZ=savedViewport[1]/16.0;
            centerChunkX=(int)Math.floor(savedChunkX);
            centerChunkZ=(int)Math.floor(savedChunkZ);
            panX=(centerChunkX-savedChunkX)*18.0*zoom;
            panY=(centerChunkZ-savedChunkZ)*18.0*zoom;
            cameraYaw=Math.toRadians(savedViewport[3]);
            cameraPitch=SurfaceTerrainProjection.clampPitch(Math.toRadians(savedViewport[4]));
        }
        NavigatorPlatformSelectionBridge.setViewType("EXPLORATION");
    }

    @Override protected void init(){
        boolean micro=width<300, compact=width<560;
        ControlBounds view=controlBounds(0), layer=controlBounds(1), down=controlBounds(2),
                up=controlBounds(3), route=controlBounds(4), clear=controlBounds(5),
                political=controlBounds(6), terrain=controlBounds(7);
        viewModeButton=addRenderableWidget(Button.builder(Component.literal(micro?"V":compact?"VIEW":"VIEW: 2D"),b->{
            terrain3D=!terrain3D;
            NavigatorPlatformSelectionBridge.setViewType(terrain3D?"DIORAMA_3D":"EXPLORATION");
            b.setMessage(Component.literal(micro?(terrain3D?"3D":"2D"):(compact?(terrain3D?"3D":"2D"):(terrain3D?"VIEW: 3D":"VIEW: 2D"))));
        }).bounds(view.x(),view.y(),view.width(),20).build());
        layerButton=addRenderableWidget(Button.builder(Component.literal(micro?"L":compact?"LAYER":"LAYER: SURFACE"),b->{
            underground=!underground;
            b.setMessage(Component.literal(micro?(underground?"U":"S"):(compact?(underground?"UNDER":"SURFACE"):(underground?"LAYER: UNDERGROUND":"LAYER: SURFACE"))));
            updateDepthButtons();
        }).bounds(layer.x(),layer.y(),layer.width(),20).build());
        depthDownButton=addRenderableWidget(Button.builder(Component.literal("DEPTH −"),b->{
            selectedSectionY--;updateDepthButtons();
        }).bounds(down.x(),down.y(),down.width(),20).build());
        depthUpButton=addRenderableWidget(Button.builder(Component.literal("DEPTH +"),b->{
            selectedSectionY++;updateDepthButtons();
        }).bounds(up.x(),up.y(),up.width(),20).build());
        routeModeButton=addRenderableWidget(Button.builder(Component.literal(micro?"R":compact?"ROUTE":"ROUTE: WALK"),b->{
            var modes=ExploredSurfaceRoutePlanner.Mode.values();
            routeMode=modes[(routeMode.ordinal()+1)%modes.length];
            b.setMessage(Component.literal(micro?routeMode.name().substring(0,1):(compact?routeMode.name():"ROUTE: "+routeMode.name())));
            recalculateRoute();
        }).bounds(route.x(),route.y(),route.width(),20).build());
        clearRouteButton=addRenderableWidget(Button.builder(Component.literal(micro?"X":compact?"CLEAR":"CLEAR ROUTE"),b->{
            selectedWaypointId="";surfaceRoute=null;routeStartX=routeStartZ=Integer.MIN_VALUE;
        }).bounds(clear.x(),clear.y(),clear.width(),20).build());
        politicalLayerButton=addRenderableWidget(Button.builder(Component.literal(micro?"P":compact?"POL":"POLITICAL: PROVINCES"),b->{
            politicalLayer=(politicalLayer+1)%4;
            b.setMessage(Component.literal(micro?new String[]{"P","R","B","P×"}[politicalLayer]
                    :(compact?new String[]{"PROV","REALM","BOTH","OFF"}[politicalLayer]
                    :switch(politicalLayer){case 0 -> "POLITICAL: PROVINCES";case 1 -> "POLITICAL: REALMS";case 2 -> "POLITICAL: BOTH";default -> "POLITICAL: OFF";})));
        }).bounds(political.x(),political.y(),political.width(),20).build());
        int bottomW=bottomActionWidth(), bottomY=height-68;
        String refreshLabel=width<260?"SYNC":width<440?"REFRESH":"REFRESH WORLD DATA";
        refreshSnapshotButton=addRenderableWidget(Button.builder(Component.literal(refreshLabel),b->{
            boolean loaded=NavigatorWorldForgeMapStore.reload();
            b.setMessage(Component.literal(loaded?(width<440?"UPDATED":"WORLD DATA: UPDATED"):(width<440?"FAILED":"REFRESH FAILED · LAST GOOD KEPT")));
        }).bounds(18,bottomY,bottomW,20).build());
        int planetX=width>=440?Math.max(18,width-190):18+bottomW+8;
        int planetW=width>=440?172:bottomW;
        String planetLabel=width<260?"3D":width<440?"3D MAP":"OPEN 3D PLANET MAP";
        dioramaButton=addRenderableWidget(Button.builder(Component.literal(planetLabel),
                b->MaqanScreenHost.open(minecraft, new NavigatorTerrain3DScreen(dimension,this)))
                .bounds(planetX,bottomY,planetW,20).build());
        terrainLayerButton=addRenderableWidget(Button.builder(Component.literal(micro?"M":compact?"MAP":"MAP: OFF"),b->{
            terrainLayer=(terrainLayer+1)%4;
            b.setMessage(Component.literal(micro?new String[]{"M","B","R","W"}[terrainLayer]
                    :(compact?new String[]{"OFF","BIOME","RELIEF","WATER"}[terrainLayer]
                    :switch(terrainLayer){case 1 -> "MAP: BIOME";case 2 -> "MAP: RELIEF";case 3 -> "MAP: WATER";default -> "MAP: OFF";})));
        }).bounds(terrain.x(),terrain.y(),terrain.width(),20).build());
        ControlBounds radar=controlBounds(8);
        radarButton=addRenderableWidget(Button.builder(Component.literal(radarLabel()),b->{
            if(hasShiftDown())radarRangeIndex=(radarRangeIndex+1)%RADAR_RANGES.length;
            else radarFilter=RadarFilter.values()[(radarFilter.ordinal()+1)%RadarFilter.values().length];
            b.setMessage(Component.literal(radarLabel()));
        }).bounds(radar.x(),radar.y(),radar.width(),20).build());
        toolsButton=addRenderableWidget(Button.builder(Component.literal("TOOLS ▾"),b->{
            controlsExpanded=!controlsExpanded;
            b.setMessage(Component.literal(controlsExpanded?"TOOLS ▴":"TOOLS ▾"));
            applyControlVisibility();
        }).bounds(Math.max(18,width-82),48,72,20).build());
        applyControlVisibility();
        updateDepthButtons();
    }

    private void applyControlVisibility(){
        if(depthDownButton!=null)depthDownButton.visible=controlsExpanded;
        if(depthUpButton!=null)depthUpButton.visible=controlsExpanded;
        if(routeModeButton!=null)routeModeButton.visible=controlsExpanded;
        if(clearRouteButton!=null)clearRouteButton.visible=controlsExpanded;
        if(politicalLayerButton!=null)politicalLayerButton.visible=controlsExpanded;
        if(terrainLayerButton!=null)terrainLayerButton.visible=controlsExpanded;
        if(radarButton!=null)radarButton.visible=controlsExpanded;
        if(refreshSnapshotButton!=null)refreshSnapshotButton.visible=controlsExpanded;
        if(dioramaButton!=null)dioramaButton.visible=controlsExpanded;
    }
    private void updateDepthButtons(){
        if(depthDownButton!=null)depthDownButton.setMessage(Component.literal("Y "+(selectedSectionY*16)));
        if(depthUpButton!=null)depthUpButton.setMessage(Component.literal("Y "+(selectedSectionY*16+15)));
    }

    @Override public void render(GuiGraphics g,int mouseX,int mouseY,float partialTick) {
        MaqanUiTheme.backdrop(g,width,height);
        MaqanUiTheme.panel(g,12,12,width-12,42);
        MaqanUiTheme.titleRight(g,font,"MAQAN  /  SURFACE CARTOGRAPHY",dimension,width);

        int mapLeft=18,mapTop=mapViewportTop(),mapRight=width-18,mapBottom=height-48;
        renderFogOfWar(g,mapLeft,mapTop,mapRight,mapBottom);
        for(int x=mapLeft;x<mapRight;x+=32)g.fill(x,mapTop,x+1,mapBottom,0x183A6680);
        for(int y=mapTop;y<mapBottom;y+=32)g.fill(mapLeft,y,mapRight,y+1,0x183A6680);

        NavigatorPlayerPosition player=NavigatorPlayerPositionTracker.current();
        // The map is a persistent world atlas, not a player-centred moving radar.
        // While auto-fit is active, every newly discovered chunk expands the fitted
        // geographic extent; old discoveries remain visible instead of scrolling out
        // of a fixed player-following square.
        updateExploredAutoFit(mapLeft, mapTop, mapRight, mapBottom);
        double viewportCenterX=(centerChunkX-panX/(18.0*zoom))*16.0;
        double viewportCenterZ=(centerChunkZ-panY/(18.0*zoom))*16.0;
        NavigatorPlatformSelectionBridge.publishViewport(dimension,
                viewportCenterX, viewportCenterZ, zoom,
                Math.toDegrees(cameraYaw), Math.toDegrees(cameraPitch));
        double cell=18.0*zoom;
        double projectionScale=terrain3D?Math.max(0.08,Math.min(24.0,cell/2.8)):cell;
        double visibleRadius=(Math.hypot(mapRight-mapLeft,mapBottom-mapTop)+2.0*Math.hypot(panX,panY))
                /Math.max(0.65,projectionScale)+10.0;
        // Query exploration data around the ACTUAL viewport center. The rendered
        // projection already applies panX/panY, but the old query bounds stayed
        // anchored to centerChunkX/Z. Panning therefore moved the viewport over
        // chunks that had never been fetched: new terrain appeared at the edge while
        // explored terrain vanished behind the fixed frame.
        int minChunkX=(int)Math.floor(viewportCenterX-visibleRadius);
        int maxChunkX=(int)Math.ceil(viewportCenterX+visibleRadius);
        int minChunkZ=(int)Math.floor(viewportCenterZ-visibleRadius);
        int maxChunkZ=(int)Math.ceil(viewportCenterZ+visibleRadius);
        List<NavigatorExplorationStore.ExploredChunk> chunks=
                NavigatorExplorationStore.chunksInBounds(dimension,minChunkX,minChunkZ,maxChunkX,maxChunkZ);
        if(!underground)refreshRouteIfPlayerMoved(player);
        List<NavigatorExplorationStore.ExploredLayer> layers=underground
                ?NavigatorExplorationStore.layersInBounds(dimension,selectedSectionY,
                        minChunkX,minChunkZ,maxChunkX,maxChunkZ):List.of();
        int visibleCells=0;
        if(!underground&&!terrain3D){
            for(NavigatorExplorationStore.ExploredChunk chunk:chunks){
                double[] projected=project(chunk.chunkX(),chunk.chunkZ(),cell,mapLeft,mapTop,mapRight,mapBottom,player);
                double px=projected[0],py=projected[1];
                if(px+cell<mapLeft||px>mapRight||py+cell<mapTop||py>mapBottom)continue;
                int base=chunk.mapColor()==0?0xFF557A68:0xFF000000|chunk.mapColor();
                if(cell>=12.0){
                    // High-detail raster: only the 256 samples captured from this explored chunk.
                    for(int rz=0;rz<16;rz++)for(int rx=0;rx<16;rx++){
                        int index=rz*16+rx;
                        int terrain=chunk.colorAt(index);
                        if(terrain==0)terrain=base;
                        int heightDelta=chunk.heightAt(index)-chunk.surfaceY();
                        int relief=Math.max(-22,Math.min(22,heightDelta/2));
                        int x0=(int)Math.floor(px+cell*rx/16.0);
                        int x1=(int)Math.ceil(px+cell*(rx+1)/16.0);
                        int y0=(int)Math.floor(py+cell*rz/16.0);
                        int y1=(int)Math.ceil(py+cell*(rz+1)/16.0);
                        g.fill(x0,y0,x1,y1,shade(terrain,14+relief));
                    }
                }else{
                    int color=shade(base,18+Math.max(0,Math.min(28,(chunk.surfaceY()-64)/4)));
                    g.fill((int)px+1,(int)py+1,(int)(px+cell-1),(int)(py+cell-1),color);
                }
                g.fill((int)px,(int)py,(int)(px+cell),(int)py+1,0x665D8A91);
                visibleCells++;
            }
        }else if(underground){
            for(NavigatorExplorationStore.ExploredLayer layer:layers){
                if(layer.sectionY()!=selectedSectionY)continue;
                double[] projected=project(layer.chunkX(),layer.chunkZ(),cell,mapLeft,mapTop,mapRight,mapBottom,player);
                double px=projected[0],py=projected[1];
                if(px+cell<mapLeft||px>mapRight||py+cell<mapTop||py>mapBottom)continue;
                int base=layer.mapColor()==0?0xFF536A83:0xFF000000|layer.mapColor();
                if(cell>=12.0){
                    for(int rz=0;rz<16;rz++)for(int rx=0;rx<16;rx++){
                        int index=rz*16+rx,blockColor=layer.colorAt(index);
                        if(blockColor==0)blockColor=layer.hasBlockRaster()?0xFF111923:base;
                        int relief=Math.max(-20,Math.min(20,(layer.heightAt(index)-layer.playerY())/2));
                        int x0=(int)Math.floor(px+cell*rx/16.0),x1=(int)Math.ceil(px+cell*(rx+1)/16.0);
                        int y0=(int)Math.floor(py+cell*rz/16.0),y1=(int)Math.ceil(py+cell*(rz+1)/16.0);
                        g.fill(x0,y0,x1,y1,shade(blockColor,12+relief));
                    }
                }else{
                    int color=shade(base,14+Math.max(0,Math.min(24,selectedSectionY<0?Math.abs(selectedSectionY):0)));
                    g.fill((int)px+1,(int)py+1,(int)(px+cell-1),(int)(py+cell-1),color);
                }
                g.fill((int)px,(int)py,(int)(px+cell),(int)py+1,0x886B9AC4);
                visibleCells++;
            }
        }

        if(!underground&&terrain3D) renderTerrain3D(g,chunks,mapLeft,mapTop,mapRight,mapBottom,cell);
        if(!underground&&!terrain3D)
            renderWorldForgeOverlay(g,cell,mapLeft,mapTop,mapRight,mapBottom,player);

        if(!underground&&surfaceRoute!=null&&surfaceRoute.found()){
            List<ExploredSurfaceRoutePlanner.Point> routePoints=surfaceRoute.points();
            for(int i=1;i<routePoints.size();i++){
                var a=routePoints.get(i-1);var b=routePoints.get(i);
                double[] pa=project(a.chunkX()+0.5,a.chunkZ()+0.5,cell,mapLeft,mapTop,mapRight,mapBottom,player);
                double[] pb=project(b.chunkX()+0.5,b.chunkZ()+0.5,cell,mapLeft,mapTop,mapRight,mapBottom,player);
                if(insideMap(pa[0],pa[1],mapLeft,mapTop,mapRight,mapBottom)
                        &&insideMap(pb[0],pb[1],mapLeft,mapTop,mapRight,mapBottom))
                    drawLine(g,(int)Math.round(pa[0]),(int)Math.round(pa[1]),
                            (int)Math.round(pb[0]),(int)Math.round(pb[1]),0xFF55E7F0);
            }
            for(var point:routePoints){
                double[] pp=project(point.chunkX()+0.5,point.chunkZ()+0.5,cell,mapLeft,mapTop,mapRight,mapBottom,player);
                if(!insideMap(pp[0],pp[1],mapLeft,mapTop,mapRight,mapBottom))continue;
                int px=(int)Math.round(pp[0]),py=(int)Math.round(pp[1]);
                g.fill(px-2,py-2,px+3,py+3,0xFF07121C);
                g.fill(px-1,py-1,px+2,py+2,0xFFB5F8FF);
            }
        }

        for(NavigatorWaypoint waypoint:NavigatorWaypointStore.all()){
            if(!waypoint.visible||waypoint.frame!=NavigatorWaypoint.CoordinateFrame.DIMENSION
                    ||!dimension.equals(waypoint.dimensionId))continue;
            double[] projected=project(waypoint.x/16.0,waypoint.z/16.0,cell,mapLeft,mapTop,mapRight,mapBottom,player);
            double wx=projected[0],wy=projected[1];
            if(wx<mapLeft||wx>mapRight||wy<mapTop||wy>mapBottom)continue;
            int mx=(int)Math.round(wx),my=(int)Math.round(wy);
            int waypointColor=waypoint.color==0?0xFFFFC66D:waypoint.color;
            if(waypoint.id.equals(selectedWaypointId)){
                g.fill(mx-8,my-8,mx+9,my-6,0xFF55E7F0);
                g.fill(mx-8,my+7,mx+9,my+9,0xFF55E7F0);
                g.fill(mx-8,my-6,mx-6,my+7,0xFF55E7F0);
                g.fill(mx+7,my-6,mx+9,my+7,0xFF55E7F0);
            }
            g.fill(mx-5,my-5,mx+6,my+6,0xDD07101A);
            g.fill(mx-3,my-3,mx+4,my+4,waypointColor);
            g.drawString(font,waypoint.icon+" "+waypoint.name,mx+7,my-5,waypointColor,false);
        }

        double[] playerPoint=player!=null&&dimension.equals(player.dimensionId())
                ?project(player.x()/16.0,player.z()/16.0,cell,mapLeft,mapTop,mapRight,mapBottom,player)
                :new double[]{(mapLeft+mapRight)/2.0+panX,(mapTop+mapBottom)/2.0+panY};
        int cx=(int)Math.round(playerPoint[0]),cy=(int)Math.round(playerPoint[1]);
        Entity hoveredRadar=renderEntityRadar(g,mouseX,mouseY,player,mapLeft,mapTop,mapRight,mapBottom);
        drawPlayerMarker(g,cx,cy,player);

        g.fill(12,height-38,width-12,height-12,0xD9101C2B);
        g.drawString(font,(underground?"VISITED DEPTH CELLS: "+visibleCells+"  ·  SECTION Y "+selectedSectionY
                :"EXPLORED SURFACE CHUNKS: "+NavigatorExplorationStore.exploredCount(dimension)),24,height-28,0xFFB6C7D8,false);
        String routeLabel=surfaceRoute==null?"RIGHT-CLICK A WAYPOINT TO ROUTE"
                :surfaceRoute.message()+"  ·  "+(surfaceRoute.found()
                    ?surfaceRoute.points().size()+" CHUNKS  ·  COST "+String.format(java.util.Locale.ROOT,"%.1f",surfaceRoute.cost())
                    :"EXPANDED "+surfaceRoute.expandedNodes()+" NODES");
        g.drawString(font,routeLabel,width/2+20,height-28,
                surfaceRoute!=null&&!surfaceRoute.found()?0xFFFFB47A:0xFF8EA8BC,false);
        super.render(g,mouseX,mouseY,partialTick);
        MaqanUiTheme.skinWidgets(this,g,font);
        if(hoveredRadar!=null){
            List<Component> tooltip=new ArrayList<>();
            tooltip.add(hoveredRadar.getDisplayName().copy().withStyle(net.minecraft.ChatFormatting.GOLD));
            tooltip.add(Component.literal("Y "+(int)Math.floor(hoveredRadar.getY())
                    +" · ΔY "+(player==null?0:(int)Math.round(hoveredRadar.getY()-player.y()))).withStyle(net.minecraft.ChatFormatting.GRAY));
            if(player!=null&&dimension.equals(player.dimensionId())){double dx=hoveredRadar.getX()-player.x(),dy=hoveredRadar.getY()-player.y(),dz=hoveredRadar.getZ()-player.z();tooltip.add(Component.literal((int)Math.round(Math.sqrt(dx*dx+dy*dy+dz*dz))+" blocks").withStyle(net.minecraft.ChatFormatting.GRAY));}
            g.renderComponentTooltip(font,tooltip,mouseX,mouseY);
        }
    }

    /**
     * Fits the complete, persistent exploration history into the rectangular map viewport.
     * Recomputed only when the number of discovered chunks changes, never per frame.
     * Manual pan/zoom disables this mode; HOME restores it.
     */
    private void updateExploredAutoFit(int left, int top, int right, int bottom) {
        if (!autoFitExplored) return;
        int count = NavigatorExplorationStore.exploredCount(dimension);
        if (count == lastAutoFitExploredCount) return;
        List<NavigatorExplorationStore.ExploredChunk> discovered =
                NavigatorExplorationStore.chunks(dimension);
        if (discovered.isEmpty()) {
            lastAutoFitExploredCount = count;
            return;
        }
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (NavigatorExplorationStore.ExploredChunk chunk : discovered) {
            minX = Math.min(minX, chunk.chunkX());
            minZ = Math.min(minZ, chunk.chunkZ());
            maxX = Math.max(maxX, chunk.chunkX());
            maxZ = Math.max(maxZ, chunk.chunkZ());
        }
        double spanX = Math.max(1.0, (double) maxX - minX + 1.0);
        double spanZ = Math.max(1.0, (double) maxZ - minZ + 1.0);
        double availableWidth = Math.max(1.0, right - left - 28.0);
        double availableHeight = Math.max(1.0, bottom - top - 28.0);
        double cell = Math.min(availableWidth / spanX, availableHeight / spanZ);
        zoom = Math.max(0.00001, Math.min(4.0, cell / 18.0));
        double centerX = (minX + (double) maxX + 1.0) * 0.5;
        double centerZ = (minZ + (double) maxZ + 1.0) * 0.5;
        centerChunkX = (int) Math.floor(centerX);
        centerChunkZ = (int) Math.floor(centerZ);
        double cellSize = 18.0 * zoom;
        panX = (centerChunkX - centerX) * cellSize;
        panY = (centerChunkZ - centerZ) * cellSize;
        lastAutoFitExploredCount = count;
    }

    /**
     * Unexplored territory is opaque cartographic fog, not a transparent viewport.
     * Its deterministic cloud field remains stable while panning; explored chunk rasters
     * are rendered above it and reveal only captured terrain.
     */
    private void renderFogOfWar(GuiGraphics g,int left,int top,int right,int bottom){
        // Fog is a geographic layer behind the persistent explored atlas, not a
        // screen-space square texture. Its noise is anchored to world chunk coords,
        // so it remains stationary while the camera pans, rotates or zooms.
        g.fill(left,top,right,bottom,0xFF101A26);
        double cell=Math.max(0.00018,18.0*zoom);
        int dimHash=dimension.hashCode();
        int minX=(int)Math.floor(centerChunkX-(right-left)*0.5/cell-panX/cell)-2;
        int maxX=(int)Math.ceil(centerChunkX+(right-left)*0.5/cell-panX/cell)+2;
        int minZ=(int)Math.floor(centerChunkZ-(bottom-top)*0.5/cell-panY/cell)-2;
        int maxZ=(int)Math.ceil(centerChunkZ+(bottom-top)*0.5/cell-panY/cell)+2;
        for(int wz=minZ;wz<=maxZ;wz++){
            for(int wx=minX;wx<=maxX;wx++){
                double px=(left+right)*0.5+(wx-centerChunkX)*cell+panX;
                double py=(top+bottom)*0.5+(wz-centerChunkZ)*cell+panY;
                if(px+cell<left||px>right||py+cell<top||py>bottom)continue;
                int hash=wx*0x45d9f3b ^ wz*0x119de1f3 ^ dimHash;
                hash=(hash^(hash>>>16))*0x45d9f3b; hash^=hash>>>16;
                int tone=hash&7,cloud=(hash>>>8)&15;
                int base=tone<3?0xFF172432:tone<6?0xFF1B2937:0xFF202E3C;
                int x0=Math.max(left,(int)Math.floor(px)),y0=Math.max(top,(int)Math.floor(py));
                int x1=Math.min(right,(int)Math.ceil(px+cell)),y1=Math.min(bottom,(int)Math.ceil(py+cell));
                if(x1<=x0||y1<=y0)continue;
                g.fill(x0,y0,x1,y1,base);
                if(cloud<11&&cell>5.0){
                    int alpha=0x18+cloud*2, fog=(alpha<<24)|0x8795A4;
                    int cx=(int)Math.round(px+cell*(((hash>>>16)&15)/16.0));
                    int cy=(int)Math.round(py+cell*(((hash>>>20)&15)/16.0));
                    int radius=Math.max(1,(int)Math.round(cell*0.32));
                    g.fill(Math.max(left,cx-radius),Math.max(top,cy-radius/2),
                            Math.min(right,cx+radius),Math.min(bottom,cy+radius/2),fog);
                }
            }
        }
        g.drawString(font,"НЕИССЛЕДОВАННАЯ ТЕРРИТОРИЯ",left+12,top+12,0xFF91A3B4,false);
    }

    private String radarLabel(){return "RADAR "+radarFilter.name()+" · "+RADAR_RANGES[radarRangeIndex]+"b";}

    /** Selects an entity already tracked by the client and publishes the same UUID to MAQAN's inspector. */
    private boolean selectRadarEntityAt(double mouseX,double mouseY){
        if(radarFilter==RadarFilter.OFF||terrain3D||underground)return false;
        Minecraft mc=Minecraft.getInstance();
        NavigatorPlayerPosition player=NavigatorPlayerPositionTracker.current();
        if(mc.level==null||player==null||!dimension.equals(player.dimensionId()))return false;
        int left=18,top=mapViewportTop(),right=width-18,bottom=height-48;
        if(!insideMap(mouseX,mouseY,left,top,right,bottom))return false;
        double range=radarRangeBlocks(),best=100.0;
        Entity nearest=null;
        for(Entity entity:mc.level.entitiesForRendering()){
            if(entity==null||!entity.isAlive()||entity==mc.player)continue;
            double dx=entity.getX()-player.x(),dz=entity.getZ()-player.z();
            if(dx*dx+dz*dz>range*range)continue;
            boolean hostile=entity instanceof Monster;
            boolean passive=entity instanceof Animal||entity instanceof AbstractVillager;
            boolean otherPlayer=entity instanceof Player;
            boolean other=!hostile&&!passive&&!otherPlayer;
            if(radarFilter==RadarFilter.HOSTILE&&!hostile)continue;
            if(radarFilter==RadarFilter.PASSIVE&&!passive)continue;
            if(radarFilter==RadarFilter.PLAYERS&&!otherPlayer)continue;
            if(radarFilter==RadarFilter.OTHER&&!other)continue;
            double[] point=project(entity.getX()/16.0,entity.getZ()/16.0,18.0*zoom,left,top,right,bottom,player);
            double x=point[0]-mouseX,y=point[1]-mouseY,distance=x*x+y*y;
            if(distance<best){best=distance;nearest=entity;}
        }
        if(nearest==null)return false;
        String id=nearest.getUUID().toString();
        String type=nearest.getType().getDescription().getString();
        String name=nearest.getDisplayName().getString();
        int vertical=(int)Math.floor(nearest.getY()-player.y());
        NavigatorPlatformSelectionBridge.publish("minecraft:entity/"+id,type,name,dimension,
                "Entity UUID: "+id+" · Y offset: "+vertical+" · distance: "
                        +(int)Math.round(Math.hypot(nearest.getX()-player.x(),nearest.getZ()-player.z()))+" blocks");
        return true;
    }

    /** Live vanilla-world radar: only entities already tracked by the client are sampled. */
    private Entity renderEntityRadar(GuiGraphics g,int mouseX,int mouseY,NavigatorPlayerPosition player,
                                     int left,int top,int right,int bottom){
        if(radarFilter==RadarFilter.OFF||terrain3D||player==null||!dimension.equals(player.dimensionId()))return null;
        Minecraft mc=Minecraft.getInstance();
        if(mc.level==null)return null;
        String cacheKey=radarFilter.name()+":"+radarRangeIndex;
        long gameTick=mc.level.getGameTime();
        if(radarCacheLevel!=mc.level||!cacheKey.equals(radarCacheKey)
                ||gameTick-radarCacheTick>=3L||gameTick<radarCacheTick){
            List<Entity> candidates=new ArrayList<>();
            double range=radarRangeBlocks(),rangeSq=range*range;
            for(Entity entity:mc.level.entitiesForRendering()){
                if(entity==null||!entity.isAlive()||entity==mc.player)continue;
                double dx=entity.getX()-player.x(),dz=entity.getZ()-player.z();
                if(dx*dx+dz*dz>rangeSq)continue;
                boolean hostile=entity instanceof Monster;
                boolean passive=entity instanceof Animal||entity instanceof AbstractVillager;
                boolean otherPlayer=entity instanceof Player;
                boolean other=!hostile&&!passive&&!otherPlayer;
                if(radarFilter==RadarFilter.HOSTILE&&!hostile)continue;
                if(radarFilter==RadarFilter.PASSIVE&&!passive)continue;
                if(radarFilter==RadarFilter.PLAYERS&&!otherPlayer)continue;
                if(radarFilter==RadarFilter.OTHER&&!other)continue;
                candidates.add(entity);
            }
            candidates.sort(Comparator.comparingDouble(entity->{
                double dx=entity.getX()-player.x(),dz=entity.getZ()-player.z();
                return dx*dx+dz*dz;
            }));
            radarCache=List.copyOf(candidates);
            radarCacheLevel=mc.level;
            radarCacheTick=gameTick;
            radarCacheKey=cacheKey;
        }
        Entity hovered=null;
        double nearest=100.0;
        int drawn=0;
        for(Entity entity:radarCache){
            if(entity==null||!entity.isAlive())continue;
            double dx=entity.getX()-player.x(),dz=entity.getZ()-player.z();
            double distanceSq=dx*dx+dz*dz;
            double radarRange=radarRangeBlocks();
            if(distanceSq>radarRange*radarRange)continue;
            boolean hostile=entity instanceof Monster;
            boolean passive=entity instanceof Animal||entity instanceof AbstractVillager;
            boolean otherPlayer=entity instanceof Player;
            boolean other=!hostile&&!passive&&!otherPlayer;
            if(radarFilter==RadarFilter.HOSTILE&&!hostile)continue;
            if(radarFilter==RadarFilter.PASSIVE&&!passive)continue;
            if(radarFilter==RadarFilter.PLAYERS&&!otherPlayer)continue;
            if(radarFilter==RadarFilter.OTHER&&!other)continue;
            double[] point=project(entity.getX()/16.0,entity.getZ()/16.0,18.0*zoom,left,top,right,bottom,player);
            if(!insideMap(point[0],point[1],left,top,right,bottom))continue;
            int x=(int)Math.round(point[0]),y=(int)Math.round(point[1]);
            int color=otherPlayer?0xFF55DDF2:hostile?0xFFFF6262:passive?0xFF8BDA91:0xFFFFC66D;
            if(otherPlayer){
                double yaw=Math.toRadians(entity.getYRot());
                int hx=x-(int)Math.round(Math.sin(yaw)*7.0);
                int hy=y+(int)Math.round(Math.cos(yaw)*7.0);
                drawLine(g,x,y,hx,hy,0xFFEAFBFF);
            }
            int radius=zoom>=1.5?4:3;
            g.fill(x-radius-2,y-radius-2,x+radius+3,y+radius+3,0xAA07101A);
            g.fill(x-radius,y-radius,x+radius+1,y+radius+1,color);
            // At close zoom show actual vanilla mob/player models, not substitute pictograms.
            if(zoom>=2.2&&drawn<8&&entity instanceof LivingEntity living){
                g.enableScissor(left,top,right,bottom);
                try{
                    InventoryScreen.renderEntityInInventoryFollowsMouse(g,x,y,18,0.0F,0.0F,living);
                }catch(RuntimeException rendererFailure){
                    // Keep the category-colored radar dot if a modded entity renderer fails.
                }finally{
                    g.disableScissor();
                }
            }
            int dy=(int)Math.round(entity.getY()-player.y());
            if(Math.abs(dy)>=8){
                String vertical=dy>0?"↑":"↓";
                g.drawString(font,vertical,x+radius+2,y-font.lineHeight/2,0xFFECEBE4,false);
            }
            double hoverDx=mouseX-x,hoverDy=mouseY-y,hoverDistance=hoverDx*hoverDx+hoverDy*hoverDy;
            if(hoverDistance<=nearest){nearest=hoverDistance;hovered=entity;}
            if(zoom>=1.65&&drawn<36){
                String name=entity.getType().getDescription().getString();
                g.drawString(font,font.plainSubstrByWidth(name,64),x+radius+3,y+radius+1,0xFFDCE7EE,false);
            }
            drawn++;
        }
        String label="RADAR "+radarFilter.name()+" · "+drawn+" entities · "+(int)radarRangeBlocks()+" blocks · SHIFT+CLICK: RANGE";
        g.drawString(font,label,left+8,top+8,0xFF9BD7F1,false);
        return hovered;
    }

    /** Renders validated political and settlement layers from the active WorldForge dimension. */
    private void renderWorldForgeOverlay(GuiGraphics g,double cell,int left,int top,int right,int bottom,
                                         NavigatorPlayerPosition player){
        WorldForgeMapSnapshot snapshot=NavigatorWorldForgeMapStore.current();
        if(snapshot==null)return;
        List<WorldForgeMapSnapshot.Territory> territories=
                NavigatorWorldForgeMapStore.territories(dimension);
        List<WorldForgeMapSnapshot.Feature> features=
                NavigatorWorldForgeMapStore.features(dimension);
        int drawnTerritories=0,drawnFeatures=0;
        if(terrainLayer!=0)renderWorldForgeTerrain(g,snapshot.terrainInDimension(dimension),cell,left,top,right,bottom,player);
        if(politicalLayer==0||politicalLayer==2)for(WorldForgeMapSnapshot.Territory territory:territories){
            List<List<WorldForgeMapGeometry.Point>> rings=new ArrayList<>();
            List<List<WorldForgeMapSnapshot.Vertex>> sourceRings=territory.rings;
            if(sourceRings==null||sourceRings.isEmpty()){
                if(territory.vertices!=null&&!territory.vertices.isEmpty())sourceRings=List.of(territory.vertices);
            }
            if(sourceRings==null)continue;
            for(List<WorldForgeMapSnapshot.Vertex> sourceRing:sourceRings){
                if(sourceRing==null||sourceRing.size()<3)continue;
                List<WorldForgeMapGeometry.Point> points=new ArrayList<>(sourceRing.size());
                for(WorldForgeMapSnapshot.Vertex vertex:sourceRing){
                    double[] projected=project(vertex.x/16.0,vertex.z/16.0,cell,left,top,right,bottom,player);
                    points.add(new WorldForgeMapGeometry.Point(projected[0],projected[1]));
                }
                List<WorldForgeMapGeometry.Point> clipped=WorldForgeMapGeometry.clipPolygon(points,left,top,right,bottom);
                if(clipped.size()>=3)rings.add(clipped);
            }
            if(rings.isEmpty())continue;
            int color=territory.id.equals(selectedWorldForgeEntityId)
                    ?0xFF65E6FF:(territory.color==0?0xFF69B8E8:(territory.color|0xFF000000));
            int alpha=Math.max(0,Math.min(160,territory.fill_alpha));
            if(alpha>0)for(WorldForgeMapGeometry.Span span:
                    WorldForgeMapGeometry.scanlineSpansRings(rings,left,top,right,bottom))
                g.fill(span.xStart(),span.y(),span.xEndExclusive(),span.y()+1,(alpha<<24)|(color&0x00FFFFFF));
            for(List<WorldForgeMapGeometry.Point> ring:rings)for(int i=0;i<ring.size();i++){
                WorldForgeMapGeometry.Point a=ring.get(i),b=ring.get((i+1)%ring.size());
                drawLine(g,(int)Math.round(a.x()),(int)Math.round(a.y()),
                        (int)Math.round(b.x()),(int)Math.round(b.y()),color);
            }
            WorldForgeMapGeometry.Point label=WorldForgeMapGeometry.interiorLabelPointRings(rings,left,top,right,bottom);
            if(insideMap(label.x(),label.y(),left,top,right,bottom))
                g.drawString(font,territory.name,(int)Math.round(label.x())+3,
                        (int)Math.round(label.y())-font.lineHeight/2,color,false);
            drawnTerritories++;
        }
        int drawnRealms=0;
        if(politicalLayer==1||politicalLayer==2)for(WorldForgeMapSnapshot.PoliticalBoundary boundary:
                NavigatorWorldForgeMapStore.boundaries(dimension)){
            int color=boundary.id.equals(selectedWorldForgeEntityId)?0xFFFFD36A:
                    (boundary.color==0?0xFFFFD36A:(boundary.color|0xFF000000));
            for(List<WorldForgeMapSnapshot.Vertex> sourceRing:boundary.rings){
                if(sourceRing==null||sourceRing.size()<3)continue;
                List<WorldForgeMapGeometry.Point> ring=new ArrayList<>(sourceRing.size());
                for(WorldForgeMapSnapshot.Vertex vertex:sourceRing){
                    double[] point=project(vertex.x/16.0,vertex.z/16.0,cell,left,top,right,bottom,player);
                    ring.add(new WorldForgeMapGeometry.Point(point[0],point[1]));
                }
                List<WorldForgeMapGeometry.Point> clipped=WorldForgeMapGeometry.clipPolygon(
                        ring,left,top,right,bottom);
                for(int i=0;i<clipped.size();i++){
                    WorldForgeMapGeometry.Point a=clipped.get(i),b=clipped.get((i+1)%clipped.size());
                    drawLine(g,(int)Math.round(a.x()),(int)Math.round(a.y()),
                            (int)Math.round(b.x()),(int)Math.round(b.y()),color);
                }
            }
            drawnRealms++;
        }
        for(WorldForgeMapSnapshot.Feature feature:features){
            if(!featureVisibleAtScale(feature))continue;
            int color=feature.id.equals(selectedWorldForgeEntityId)
                    ?0xFF65E6FF:(feature.color==0?0xFFFFC66D:(feature.color|0xFF000000));
            if(feature.rings!=null)for(List<WorldForgeMapSnapshot.Vertex> sourceRing:feature.rings){
                if(sourceRing==null||sourceRing.size()<3)continue;
                List<WorldForgeMapGeometry.Point> ring=new ArrayList<>(sourceRing.size());
                for(WorldForgeMapSnapshot.Vertex vertex:sourceRing){
                    double[] point=project(vertex.x/16.0,vertex.z/16.0,cell,left,top,right,bottom,player);
                    ring.add(new WorldForgeMapGeometry.Point(point[0],point[1]));
                }
                List<WorldForgeMapGeometry.Point> clipped=WorldForgeMapGeometry.clipPolygon(ring,left,top,right,bottom);
                for(int i=0;i<clipped.size();i++){
                    var a=clipped.get(i);var b=clipped.get((i+1)%clipped.size());
                    drawLine(g,(int)Math.round(a.x()),(int)Math.round(a.y()),
                            (int)Math.round(b.x()),(int)Math.round(b.y()),color);
                }
            }
            if(feature.path!=null&&feature.path.size()>1){
                for(int i=1;i<feature.path.size();i++){
                    var a=feature.path.get(i-1);var b=feature.path.get(i);
                    double[] pa=project(a.x/16.0,a.z/16.0,cell,left,top,right,bottom,player);
                    double[] pb=project(b.x/16.0,b.z/16.0,cell,left,top,right,bottom,player);
                    drawClippedLine(g,pa[0],pa[1],pb[0],pb[1],left,top,right,bottom,color);
                }
            }
            double[] projected=project(feature.x/16.0,feature.z/16.0,cell,
                    left,top,right,bottom,player);
            if(!insideMap(projected[0],projected[1],left,top,right,bottom))continue;
            int x=(int)Math.round(projected[0]),y=(int)Math.round(projected[1]);
            g.fill(x-4,y-4,x+5,y+5,0xDD07101A);
            g.fill(x-2,y-2,x+3,y+3,color);
            drawnFeatures++;
        }
        if(drawnTerritories>0||drawnFeatures>0||drawnRealms>0)
            g.drawString(font,"WORLDFORGE  ·  "+drawnTerritories+" PROVINCES  ·  "
                    +drawnRealms+" REALMS  ·  "+drawnFeatures+" FEATURES",left+8,top+8,0xFF9BD7F1,false);
    }


    /** Strategic LOD keeps settlement/army anchors visible; local infrastructure appears as zoom increases. */
    private boolean featureVisibleAtScale(WorldForgeMapSnapshot.Feature feature){
        if(feature==null)return false;
        if(feature.id!=null&&feature.id.equals(selectedWorldForgeEntityId))return true;
        String kind=feature.kind==null?"":feature.kind;
        if(zoom<0.30)return kind.equals("settlement")||kind.equals("army")
                ||kind.equals("administrative_title")||kind.equals("region_capital");
        if(zoom<0.65)return !kind.equals("settlement_building")&&!kind.equals("land_parcel")
                &&!kind.equals("army_unit");
        if(zoom<1.25)return !kind.equals("settlement_building")&&!kind.equals("land_parcel")
                &&!kind.equals("army_unit");
        if(zoom<2.0)return !kind.equals("army_unit");
        return true;
    }

    /** Draws only the downsampled, bounded WorldForge planet raster in the visible viewport. */
    private void renderWorldForgeTerrain(GuiGraphics g,WorldForgeMapSnapshot.Terrain terrain,double cell,
                                         int left,int top,int right,int bottom,NavigatorPlayerPosition player){
        if(terrain==null||terrain.sampleCount()<=0)return;
        double sampleBlocks=terrain.step_pixels*terrain.blocks_per_pixel;
        double sampleChunks=sampleBlocks/16.0;
        double tile=Math.max(1.0,cell*sampleChunks);
        // Convert the viewport's conservative world-space bounding circle to raster indices.
        // This avoids scanning a 256x256 planet raster on every frame while panning/zooming.
        double radiusChunks=Math.hypot((right-left)/2.0,(bottom-top)/2.0)/Math.max(0.01,cell)
                +Math.hypot(panX,panY)/Math.max(0.01,cell)+2.0;
        double minWorldX=(centerChunkX-radiusChunks)*16.0,maxWorldX=(centerChunkX+radiusChunks)*16.0;
        double minWorldZ=(centerChunkZ-radiusChunks)*16.0,maxWorldZ=(centerChunkZ+radiusChunks)*16.0;
        int minX=Math.max(0,(int)Math.floor((minWorldX-terrain.origin_x)/sampleBlocks)-1);
        int maxX=Math.min(terrain.width-1,(int)Math.ceil((maxWorldX-terrain.origin_x)/sampleBlocks)+1);
        int minZ=Math.max(0,(int)Math.floor((minWorldZ-terrain.origin_z)/sampleBlocks)-1);
        int maxZ=Math.min(terrain.height-1,(int)Math.ceil((maxWorldZ-terrain.origin_z)/sampleBlocks)+1);
        int sampleStride=tile<2.0?Math.max(1,(int)Math.ceil(2.0/tile)):1;
        for(int rz=minZ;rz<=maxZ;rz+=sampleStride)for(int rx=minX;rx<=maxX;rx+=sampleStride){
            int i=rz*terrain.width+rx;
            double drawTile=tile*sampleStride;
            double worldX=terrain.origin_x+(rx*terrain.step_pixels+terrain.step_pixels*sampleStride*0.5)*terrain.blocks_per_pixel;
            double worldZ=terrain.origin_z+(rz*terrain.step_pixels+terrain.step_pixels*sampleStride*0.5)*terrain.blocks_per_pixel;
            double[] point=project(worldX/16.0,worldZ/16.0,cell,left,top,right,bottom,player);
            double px=point[0]-drawTile/2.0,py=point[1]-drawTile/2.0;
            if(px+drawTile<left||px>right||py+drawTile<top||py>bottom)continue;
            int color;
            int river=terrain.river_values[i];
            if(terrainLayer==1){
                int index=terrain.biome_indices[i];
                color=terrain.biome_colors.length>index?terrain.biome_colors[index]:0xFF657B68;
            }else if(terrainLayer==2){
                int height=terrain.heights[i];
                int relief=Math.max(-70,Math.min(70,(height-64)/2));
                color=shade(0xFF657B68,relief);
            }else{
                if(river==0)continue;
                color=river>=200?0xFF3C9EDB:0xFF65C8E8;
            }
            int inset=drawTile>=3?1:0;
            int x0=Math.max(left,(int)Math.floor(px)+inset),y0=Math.max(top,(int)Math.floor(py)+inset);
            int x1=Math.min(right,(int)Math.ceil(px+drawTile)),y1=Math.min(bottom,(int)Math.ceil(py+drawTile));
            if(x1>x0&&y1>y0)g.fill(x0,y0,x1,y1,0xFF000000|(color&0x00FFFFFF));
            if(terrainLayer==3&&drawTile>=8){
                int strength=Math.max(1,Math.min(3,river/80));
                g.fill((int)(point[0]-strength),(int)(point[1]-strength),
                        (int)(point[0]+strength+1),(int)(point[1]+strength+1),0xFF8BDCF4);
            }
        }
        String label=switch(terrainLayer){case 1->"BIOME MAP";case 2->"ELEVATION";case 3->"RIVERS & WATER";default->"";};
        g.drawString(font,"WORLDFORGE TERRAIN  ·  "+label+"  ·  "+terrain.width+"×"+terrain.height,
                left+8,top+20,0xFFD0E7F2,false);
    }

    /** Selects an imported WorldForge feature or territory and publishes its identity to MAQAN Inspector. */
    private boolean selectWorldForgeAt(double mouseX,double mouseY) {
        if(underground||terrain3D)return false;
        int left=18,top=mapViewportTop(),right=width-18,bottom=height-48;
        if(!insideMap(mouseX,mouseY,left,top,right,bottom))return false;
        WorldForgeMapSnapshot snapshot=NavigatorWorldForgeMapStore.current();
        if(snapshot==null)return false;
        NavigatorPlayerPosition player=NavigatorPlayerPositionTracker.current();
        double cell=18.0*zoom;

        // POI markers take priority over territory fills.
        WorldForgeMapSnapshot.Feature nearest=null;
        double bestDistance=64.0;
        for(WorldForgeMapSnapshot.Feature feature:NavigatorWorldForgeMapStore.features(dimension)){
            if(!featureVisibleAtScale(feature))continue;
            double[] anchor=project(feature.x/16.0,feature.z/16.0,cell,left,top,right,bottom,player);
            double dx=anchor[0]-mouseX,dy=anchor[1]-mouseY,distance=dx*dx+dy*dy;
            if(distance<=bestDistance){bestDistance=distance;nearest=feature;}
            if(feature.path!=null)for(int i=1;i<feature.path.size();i++){
                var va=feature.path.get(i-1);var vb=feature.path.get(i);
                double[] pa=project(va.x/16.0,va.z/16.0,cell,left,top,right,bottom,player);
                double[] pb=project(vb.x/16.0,vb.z/16.0,cell,left,top,right,bottom,player);
                distance=segmentDistanceSquared(mouseX,mouseY,pa[0],pa[1],pb[0],pb[1]);
                if(distance<=bestDistance){bestDistance=distance;nearest=feature;}
            }
            if(feature.rings!=null)for(List<WorldForgeMapSnapshot.Vertex> sourceRing:feature.rings){
                if(sourceRing==null||sourceRing.size()<3)continue;
                List<WorldForgeMapGeometry.Point> ring=new ArrayList<>(sourceRing.size());
                for(WorldForgeMapSnapshot.Vertex vertex:sourceRing){
                    double[] point=project(vertex.x/16.0,vertex.z/16.0,cell,left,top,right,bottom,player);
                    ring.add(new WorldForgeMapGeometry.Point(point[0],point[1]));
                }
                if(WorldForgeMapGeometry.containsPoint(ring,mouseX,mouseY)){
                    bestDistance=0;nearest=feature;break;
                }
                for(int i=0;i<ring.size();i++){
                    var va=ring.get(i);var vb=ring.get((i+1)%ring.size());
                    distance=segmentDistanceSquared(mouseX,mouseY,va.x(),va.y(),vb.x(),vb.y());
                    if(distance<=bestDistance){bestDistance=distance;nearest=feature;}
                }
            }
        }
        if(nearest!=null){
            selectedWorldForgeEntityId=nearest.id;
            List<String> context=new ArrayList<>();
            addContext(context,"kind",nearest.kind);
            addContext(context,"subtype",nearest.subtype);
            addContext(context,"realm",nearest.realm_id);
            addContext(context,"territory",nearest.territory_id);
            addContext(context,"race",nearest.race_id);
            addContext(context,"culture",nearest.culture_id);
            if(nearest.attributes!=null){
                int included=0;
                for(Map.Entry<String,String> entry:nearest.attributes.entrySet()){
                    if(included++>=16)break;
                    addContext(context,entry.getKey(),entry.getValue());
                }
            }
            NavigatorPlatformSelectionBridge.publish("worldforge:feature/"+nearest.id,
                    nearest.kind,nearest.name,dimension,String.join(" · ",context));
            return true;
        }

        if(politicalLayer==1||politicalLayer==2){
            WorldForgeMapSnapshot.PoliticalBoundary nearestBoundary=null;
            double nearestDistance=36.0;
            for(WorldForgeMapSnapshot.PoliticalBoundary boundary:NavigatorWorldForgeMapStore.boundaries(dimension)){
                for(List<WorldForgeMapSnapshot.Vertex> sourceRing:boundary.rings){
                    if(sourceRing==null||sourceRing.size()<2)continue;
                    List<WorldForgeMapGeometry.Point> ring=new ArrayList<>(sourceRing.size());
                    for(WorldForgeMapSnapshot.Vertex vertex:sourceRing){
                        double[] point=project(vertex.x/16.0,vertex.z/16.0,cell,left,top,right,bottom,player);
                        ring.add(new WorldForgeMapGeometry.Point(point[0],point[1]));
                    }
                    for(int i=0;i<ring.size();i++){
                        var a=ring.get(i);var b=ring.get((i+1)%ring.size());
                        double distance=segmentDistanceSquared(mouseX,mouseY,a.x(),a.y(),b.x(),b.y());
                        if(distance<=nearestDistance){nearestDistance=distance;nearestBoundary=boundary;}
                    }
                }
            }
            if(nearestBoundary!=null){
                selectedWorldForgeEntityId=nearestBoundary.id;
                List<String> context=new ArrayList<>();
                addContext(context,"realm id",nearestBoundary.realm_id);
                addContext(context,"ruler",nearestBoundary.ruler);
                addContext(context,"relation",nearestBoundary.relation);
                addContext(context,"overlord",nearestBoundary.overlord_id);
                if(nearestBoundary.subjects!=null)addContext(context,"subjects",String.join(", ",nearestBoundary.subjects));
                if(nearestBoundary.attributes!=null){
                    addContext(context,"government",nearestBoundary.attributes.get("realm.government"));
                    addContext(context,"race",nearestBoundary.attributes.get("realm.race"));
                    addContext(context,"culture",nearestBoundary.attributes.get("realm.culture"));
                }
                NavigatorPlatformSelectionBridge.publish("worldforge:realm/"+nearestBoundary.realm_id,
                        "realm",nearestBoundary.name,dimension,String.join(" · ",context));
                return true;
            }
        }
        if(politicalLayer==1)return false;

        List<WorldForgeMapSnapshot.Territory> territories=
                NavigatorWorldForgeMapStore.territories(dimension);
        for(int index=territories.size()-1;index>=0;index--){
            WorldForgeMapSnapshot.Territory territory=territories.get(index);
            List<List<WorldForgeMapGeometry.Point>> rings=new ArrayList<>();
            List<List<WorldForgeMapSnapshot.Vertex>> sourceRings=territory.rings;
            if(sourceRings==null||sourceRings.isEmpty()){
                if(territory.vertices!=null&&!territory.vertices.isEmpty())sourceRings=List.of(territory.vertices);
            }
            if(sourceRings==null)continue;
            for(List<WorldForgeMapSnapshot.Vertex> sourceRing:sourceRings){
                if(sourceRing==null||sourceRing.size()<3)continue;
                List<WorldForgeMapGeometry.Point> ring=new ArrayList<>(sourceRing.size());
                for(WorldForgeMapSnapshot.Vertex vertex:sourceRing){
                    double[] point=project(vertex.x/16.0,vertex.z/16.0,cell,left,top,right,bottom,player);
                    ring.add(new WorldForgeMapGeometry.Point(point[0],point[1]));
                }
                rings.add(ring);
            }
            if(!WorldForgeMapGeometry.containsPointRings(rings,mouseX,mouseY))continue;
            selectedWorldForgeEntityId=territory.id;
            List<String> context=new ArrayList<>();
            addContext(context,"realm",territory.realm_name);
            addContext(context,"government",territory.government);
            addContext(context,"administrative title",territory.administrative_title_id);
            addContext(context,"control",territory.control_status);
            addContext(context,"race",territory.race_id);
            addContext(context,"culture",territory.culture_id);
            if(territory.attributes!=null)addContext(context,"ruler",territory.attributes.get("realm_ruler"));
            NavigatorPlatformSelectionBridge.publish("worldforge:territory/"+territory.id,
                    "province",territory.name,dimension,String.join(" · ",context));
            return true;
        }
        return false;
    }

    private static double segmentDistanceSquared(double px,double py,double ax,double ay,double bx,double by){
        double dx=bx-ax,dy=by-ay,length=dx*dx+dy*dy;
        if(length<=1e-12){double x=px-ax,y=py-ay;return x*x+y*y;}
        double t=Math.max(0.0,Math.min(1.0,((px-ax)*dx+(py-ay)*dy)/length));
        double x=px-(ax+t*dx),y=py-(ay+t*dy);
        return x*x+y*y;
    }

    private static void addContext(List<String> target,String label,String value){
        if(value!=null&&!value.isBlank())target.add(label+": "+value.trim());
    }

    private record TerrainPixel(double depth,int x,int y,int color) {}
    private void renderTerrain3D(GuiGraphics g,List<NavigatorExplorationStore.ExploredChunk> chunks,
                                 int left,int top,int right,int bottom,double cell){
        // Render only persisted samples from chunks explicitly explored by this player.
        List<TerrainPixel> pixels=new ArrayList<>();
        double unit=Math.max(1.0,Math.min(5.0,cell/16.0));
        double scale=Math.max(0.08,Math.min(24.0,cell/2.8));
        double originX=(left+right)/2.0+panX,originY=(top+bottom)/2.0+panY;
        // Conservative radius in chunk-space: the projection rotates terrain, so a
        // circular bound safely covers every visible corner without scanning all history.
        double visibleRadius=(Math.hypot(right-left,bottom-top)+Math.hypot(panX,panY))
                /Math.max(0.65,scale)+10.0;
        double viewportChunkX=centerChunkX-panX/Math.max(1.0,18.0*zoom);
        double viewportChunkZ=centerChunkZ-panY/Math.max(1.0,18.0*zoom);
        int minChunkX=(int)Math.floor(viewportChunkX-visibleRadius);
        int maxChunkX=(int)Math.ceil(viewportChunkX+visibleRadius);
        int minChunkZ=(int)Math.floor(viewportChunkZ-visibleRadius);
        int maxChunkZ=(int)Math.ceil(viewportChunkZ+visibleRadius);
        for(var chunk:chunks){
            if(chunk.chunkX()<minChunkX||chunk.chunkX()>maxChunkX
                    ||chunk.chunkZ()<minChunkZ||chunk.chunkZ()>maxChunkZ)continue;
            for(int z=0;z<16;z++)for(int x=0;x<16;x++){
                int index=z*16+x;
                double localX=(chunk.chunkX()-centerChunkX)+(x+0.5)/16.0;
                double localZ=(chunk.chunkZ()-centerChunkZ)+(z+0.5)/16.0;
                double h=chunk.heightAt(index)-chunk.surfaceY();
                var p=SurfaceTerrainProjection.project(localX,localZ,h,cameraYaw,cameraPitch,
                        scale,originX,originY,terrainHeightScale);
                int px=(int)Math.round(p.x()),py=(int)Math.round(p.y());
                if(px+8<left||px>right||py+8<top||py>bottom)continue;
                int color=chunk.colorAt(index);
                if(color==0)color=chunk.mapColor()==0?0xFF557A68:chunk.mapColor();
                int relief=(int)Math.max(-30,Math.min(30,h/2.0));
                pixels.add(new TerrainPixel(p.depth(),px,py,shade(color,relief)));
            }
        }
        pixels.sort(Comparator.comparingDouble(TerrainPixel::depth));
        int pixelSize=(int)Math.max(2,Math.min(7,unit*1.6));
        for(TerrainPixel pixel:pixels)
            g.fill(pixel.x(),pixel.y(),pixel.x()+pixelSize,pixel.y()+pixelSize,pixel.color());
        g.drawString(font,"3D TERRAIN  ·  RIGHT-DRAG: ROTATE  ·  WHEEL: ZOOM",left+8,top+8,0xFF9CCBDE,false);
    }

    private void refreshRouteIfPlayerMoved(NavigatorPlayerPosition player){
        if(selectedWaypointId.isBlank()||player==null||!dimension.equals(player.dimensionId()))return;
        int sx=((int)Math.floor(player.x()))>>4,sz=((int)Math.floor(player.z()))>>4;
        if(sx!=routeStartX||sz!=routeStartZ)recalculateRoute();
    }
    private void recalculateRoute(){
        NavigatorWaypoint target=NavigatorWaypointStore.all().stream()
                .filter(w->w.id.equals(selectedWaypointId)&&w.visible
                        &&w.frame==NavigatorWaypoint.CoordinateFrame.DIMENSION
                        &&dimension.equals(w.dimensionId)).findFirst().orElse(null);
        NavigatorPlayerPosition player=NavigatorPlayerPositionTracker.current();
        if(target==null||player==null||!dimension.equals(player.dimensionId())){
            surfaceRoute=null;return;
        }
        routeStartX=((int)Math.floor(player.x()))>>4;
        routeStartZ=((int)Math.floor(player.z()))>>4;
        int goalX=((int)Math.floor(target.x))>>4,goalZ=((int)Math.floor(target.z))>>4;
        surfaceRoute=ExploredSurfaceRoutePlanner.find(NavigatorExplorationStore.chunks(dimension),
                routeStartX,routeStartZ,goalX,goalZ,routeMode);
    }
    private boolean selectWaypointAt(double mouseX,double mouseY){
        NavigatorPlayerPosition player=NavigatorPlayerPositionTracker.current();
        int mapLeft=18,mapTop=mapViewportTop(),mapRight=width-18,mapBottom=height-48;
        if(mouseX<mapLeft||mouseX>mapRight||mouseY<mapTop||mouseY>mapBottom||underground)return false;
        double cell=18.0*zoom,best=100.0;
        NavigatorWaypoint selected=null;
        for(NavigatorWaypoint waypoint:NavigatorWaypointStore.all()){
            if(!waypoint.visible||waypoint.frame!=NavigatorWaypoint.CoordinateFrame.DIMENSION
                    ||!dimension.equals(waypoint.dimensionId))continue;
            double[] point=project(waypoint.x/16.0,waypoint.z/16.0,cell,
                    mapLeft,mapTop,mapRight,mapBottom,player);
            double dx=point[0]-mouseX,dy=point[1]-mouseY,dist=dx*dx+dy*dy;
            if(dist<best){best=dist;selected=waypoint;}
        }
        if(selected==null)return false;
        selectedWaypointId=selected.id;
        recalculateRoute();
        return true;
    }

    private static boolean insideMap(double x,double y,int left,int top,int right,int bottom){
        return x>=left&&x<=right&&y>=top&&y<=bottom;
    }

    private double[] project(double chunkX,double chunkZ,double cell,
                              int mapLeft,int mapTop,int mapRight,int mapBottom,
                              NavigatorPlayerPosition player){
        double dx=(chunkX-centerChunkX)*cell,dz=(chunkZ-centerChunkZ)*cell;
        if(player!=null&&NavigatorPlayerMarkerPreferences.tracking()==NavigatorPlayerMarkerPreferences.Tracking.LOCK_HEADING){
            double yaw=Math.toRadians(player.yaw());
            double headingX=-Math.sin(yaw),headingY=Math.cos(yaw);
            double rotation=-Math.PI/2.0-Math.atan2(headingY,headingX);
            double cos=Math.cos(rotation),sin=Math.sin(rotation);
            double rx=dx*cos-dz*sin,rz=dx*sin+dz*cos;
            dx=rx;dz=rz;
        }
        return new double[]{(mapLeft+mapRight)/2.0+dx+panX,
                (mapTop+mapBottom)/2.0+dz+panY};
    }

    private void drawPlayerMarker(GuiGraphics g,int x,int y,NavigatorPlayerPosition player){
        if(!NavigatorPlayerMarkerPreferences.visible())return;
        int color=NavigatorPlayerMarkerPreferences.color();
        int radius=Math.max(4,(int)Math.round(7*NavigatorPlayerMarkerPreferences.scale()));
        g.fill(x-radius-4,y-radius-4,x+radius+5,y-radius-2,0x6655DDEE);
        g.fill(x-radius-4,y+radius+3,x+radius+5,y+radius+5,0x6655DDEE);
        g.fill(x-radius-4,y-radius-2,x-radius-2,y+radius+4,0x6655DDEE);
        g.fill(x+radius+3,y-radius-2,x+radius+5,y+radius+4,0x6655DDEE);
        switch(NavigatorPlayerMarkerPreferences.shape()){
            case DOT -> g.fill(x-3,y-3,x+4,y+4,color);
            case TRIANGLE -> {
                g.fill(x,y-radius,x+1,y-radius+1,color);
                g.fill(x-1,y-radius+1,x+2,y-radius+2,color);
                g.fill(x-2,y-radius+2,x+3,y-radius+3,color);
                g.fill(x-3,y-radius+3,x+4,y+3,color);
                g.fill(x-2,y+3,x+3,y+4,color);
            }
            case ARROW,SHIP -> {
                g.fill(x-1,y-radius,x+2,y+radius+1,color);
                g.fill(x-2,y-radius+3,x-1,y+radius-2,color);
                g.fill(x+2,y-radius+3,x+3,y+radius-2,color);
            }
        }
        if(player!=null&&NavigatorPlayerMarkerPreferences.showHeading()){
            double yaw=NavigatorPlayerMarkerPreferences.tracking()==NavigatorPlayerMarkerPreferences.Tracking.LOCK_HEADING
                    ?Math.PI:Math.toRadians(player.yaw());
            int ex=x-(int)Math.round(Math.sin(yaw)*(radius+12));
            int ey=y+(int)Math.round(Math.cos(yaw)*(radius+12));
            drawLine(g,x,y,ex,ey,color);
        }
        if(player!=null&&NavigatorPlayerMarkerPreferences.showVelocity()&&player.speed()>0.01){
            double length=Math.sqrt(player.velocityX()*player.velocityX()+player.velocityZ()*player.velocityZ());
            if(length>0.001)drawLine(g,x,y,x+(int)Math.round(player.velocityX()/length*28),
                    y+(int)Math.round(player.velocityZ()/length*28),0xFFB8E9FF);
        }
        if(NavigatorPlayerMarkerPreferences.showLabel())
            g.drawString(font,"YOU",x+radius+8,y-radius-5,color,false);
        if(player!=null&&NavigatorPlayerMarkerPreferences.showRange())
            g.drawString(font,String.format(java.util.Locale.ROOT,"%.2f blocks/t",player.speed()),
                    x+radius+8,y+radius+2,0xFF9BB4C8,false);
    }
    /** Liang-Barsky clipping prevents distant world-scale road segments from causing huge raster loops. */
    private static void drawClippedLine(GuiGraphics g,double x0,double y0,double x1,double y1,
                                        int left,int top,int right,int bottom,int color){
        double dx=x1-x0,dy=y1-y0,t0=0.0,t1=1.0;
        double[] p={-dx,dx,-dy,dy},q={x0-left,right-x0,y0-top,bottom-y0};
        for(int i=0;i<4;i++){
            if(Math.abs(p[i])<1e-12){if(q[i]<0)return;continue;}
            double r=q[i]/p[i];
            if(p[i]<0){if(r>t1)return;t0=Math.max(t0,r);}
            else{if(r<t0)return;t1=Math.min(t1,r);}
        }
        drawLine(g,(int)Math.round(x0+t0*dx),(int)Math.round(y0+t0*dy),
                (int)Math.round(x0+t1*dx),(int)Math.round(y0+t1*dy),color);
    }

    private static void drawLine(GuiGraphics g,int x1,int y1,int x2,int y2,int color){
        int steps=Math.max(1,Math.max(Math.abs(x2-x1),Math.abs(y2-y1)));
        for(int i=0;i<=steps;i++){
            double t=(double)i/steps;
            int x=(int)Math.round(x1+(x2-x1)*t),y=(int)Math.round(y1+(y2-y1)*t);
            g.fill(x,y,x+2,y+2,color);
        }
    }
    private static int shade(int argb,int amount){
        int r=Math.max(0,Math.min(255,((argb>>16)&255)+amount));
        int green=Math.max(0,Math.min(255,((argb>>8)&255)+amount));
        int b=Math.max(0,Math.min(255,(argb&255)+amount));
        // Minecraft MapColor.col is RGB-only (alpha=0). Preserve explicit alpha,
        // but make raw map-color samples fully opaque or the explored map vanishes.
        int alpha=(argb>>>24)&255;
        if(alpha==0)alpha=255;
        return (alpha<<24)|(r<<16)|(green<<8)|b;
    }
    @Override public void tick() {
        super.tick();
        com.maqan.galacticnavigator.navigation.NavigatorWorldForgeMapStore.ensureLiveFeed();
        if (minecraft == null || minecraft.getWindow() == null || dragging || cameraDrag) return;
        long window = minecraft.getWindow().getWindow();
        if (window == 0L) return;
        double mouseX = minecraft.mouseHandler.xpos() * width / Math.max(1.0D, minecraft.getWindow().getScreenWidth());
        double mouseY = minecraft.mouseHandler.ypos() * height / Math.max(1.0D, minecraft.getWindow().getScreenHeight());
        int left = 18, top = mapViewportTop(), right = width - 18, bottom = height - 48;
        if (!insideMap(mouseX, mouseY, left, top, right, bottom)) return;
        double step = EDGE_SCROLL_STEPS[edgeScrollSpeed];
        if (step <= 0.0D) return;
        int edge = Math.max(8, Math.min(42, Math.min(width, height) / 22));
        double dx = 0.0D, dy = 0.0D;
        if (mouseX < left + edge) dx += step * (1.0D - Math.max(0.0D, mouseX - left) / edge);
        else if (mouseX > right - edge) dx -= step * (1.0D - Math.max(0.0D, right - mouseX) / edge);
        if (mouseY < top + edge) dy += step * (1.0D - Math.max(0.0D, mouseY - top) / edge);
        else if (mouseY > bottom - edge) dy -= step * (1.0D - Math.max(0.0D, bottom - mouseY) / edge);
        if (dx != 0.0D || dy != 0.0D) {
            autoFitExplored = false;
            panX += dx;
            panY += dy;
            if (NavigatorPlayerMarkerPreferences.tracking() != NavigatorPlayerMarkerPreferences.Tracking.FREE)
                NavigatorPlayerMarkerPreferences.setTracking(NavigatorPlayerMarkerPreferences.Tracking.FREE);
        }
    }

    @Override public boolean mouseClicked(double x,double y,int button){
        if(super.mouseClicked(x,y,button))return true;
        int left=18,top=mapViewportTop(),right=width-18,bottom=height-48;
        if(button==1&&selectWaypointAt(x,y))return true;
        // Begin panning on any point of the map, including unknown/fogged terrain.
        // Resolve object selection on release only when this was a click, not a drag.
        if((button==0||button==2)&&insideMap(x,y,left,top,right,bottom)){
            dragging=true;dragMoved=false;dragStartX=x;dragStartY=y;
            dragX=x;dragY=y;cameraDrag=button==2;return true;
        }
        return false;
    }
    @Override public boolean mouseReleased(double x,double y,int button){
        boolean handled=super.mouseReleased(x,y,button);
        if((button==0||button==2)&&dragging){
            boolean click=!dragMoved;
            dragging=false;cameraDrag=false;
            if(click&&button==0){
                if(selectRadarEntityAt(dragStartX,dragStartY))return true;
                if(selectWorldForgeAt(dragStartX,dragStartY))return true;
            }
            return true;
        }
        return handled;
    }
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy){
        if(dragging&&button==2&&cameraDrag&&terrain3D){
            if(Math.abs(x-dragStartX)+Math.abs(y-dragStartY)>2)dragMoved=true;
            cameraYaw+=dx*0.012;cameraPitch=SurfaceTerrainProjection.clampPitch(cameraPitch+dy*0.009);return true;
        }
        if(dragging&&button==0){
            if(Math.abs(x-dragStartX)+Math.abs(y-dragStartY)>2)dragMoved=true;
            autoFitExplored=false;
            panX+=dx;panY+=dy;
            if (NavigatorPlayerMarkerPreferences.tracking() != NavigatorPlayerMarkerPreferences.Tracking.FREE)
                NavigatorPlayerMarkerPreferences.setTracking(NavigatorPlayerMarkerPreferences.Tracking.FREE);
            return true;
        }
        return super.mouseDragged(x,y,button,dx,dy);
    }
    @Override public boolean keyPressed(int keyCode,int scanCode,int modifiers){
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_4) {
            edgeScrollSpeed = keyCode - GLFW.GLFW_KEY_0;
            if (minecraft != null && minecraft.player != null)
                minecraft.player.displayClientMessage(Component.literal("Скорость прокрутки карты: " + edgeScrollSpeed + "/4"), true);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_HOME) {
            autoFitExplored = true;
            lastAutoFitExploredCount = -1;
            return true;
        }
        // Paradox-style camera angle controls. These affect only the map camera,
        // never the player camera or the RTS command ray.
        if (terrain3D && (keyCode == GLFW.GLFW_KEY_Q || keyCode == GLFW.GLFW_KEY_E
                || keyCode == GLFW.GLFW_KEY_R || keyCode == GLFW.GLFW_KEY_F)) {
            if (keyCode == GLFW.GLFW_KEY_Q) cameraYaw -= Math.toRadians(5.0);
            if (keyCode == GLFW.GLFW_KEY_E) cameraYaw += Math.toRadians(5.0);
            if (keyCode == GLFW.GLFW_KEY_R) cameraPitch = SurfaceTerrainProjection.clampPitch(cameraPitch - Math.toRadians(4.0));
            if (keyCode == GLFW.GLFW_KEY_F) cameraPitch = SurfaceTerrainProjection.clampPitch(cameraPitch + Math.toRadians(4.0));
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_W || keyCode == GLFW.GLFW_KEY_A
                || keyCode == GLFW.GLFW_KEY_S || keyCode == GLFW.GLFW_KEY_D) {
            autoFitExplored = false;
            double step = EDGE_SCROLL_STEPS[edgeScrollSpeed];
            if (keyCode == GLFW.GLFW_KEY_W) panY += step;
            if (keyCode == GLFW.GLFW_KEY_S) panY -= step;
            if (keyCode == GLFW.GLFW_KEY_A) panX += step;
            if (keyCode == GLFW.GLFW_KEY_D) panX -= step;
            if (NavigatorPlayerMarkerPreferences.tracking() != NavigatorPlayerMarkerPreferences.Tracking.FREE)
                NavigatorPlayerMarkerPreferences.setTracking(NavigatorPlayerMarkerPreferences.Tracking.FREE);
            return true;
        }
        return super.keyPressed(keyCode,scanCode,modifiers);
    }
    @Override public boolean mouseScrolled(double x,double y,double delta){
        if (delta == 0) return false;
        int left=18,top=mapViewportTop(),right=width-18,bottom=height-48;
        if (!insideMap(x,y,left,top,right,bottom)) return super.mouseScrolled(x,y,delta);
        double factor=delta>0?1.15:1.0/1.15;
        autoFitExplored=false;
        double nextZoom=Math.max(0.00001,Math.min(4.0,zoom*factor));
        if (nextZoom==zoom) return true;
        double centerX=(left+right)/2.0,centerY=(top+bottom)/2.0;
        // Preserve the world point beneath the cursor while changing scale.
        panX=x-centerX-(x-centerX-panX)*(nextZoom/zoom);
        panY=y-centerY-(y-centerY-panY)*(nextZoom/zoom);
        zoom=nextZoom;
        return true;
    }
    @Override public void onClose(){if(minecraft!=null)MaqanScreenHost.back(minecraft, parent);else super.onClose();}
}
