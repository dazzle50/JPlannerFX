/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.gui.gantt;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

import javafx.scene.canvas.GraphicsContext;
import rjc.jplanner.gui.PlanContext;
import rjc.jplanner.gui.tasks.TasksData;
import rjc.jplanner.gui.tasks.TasksView;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.tasks.Dependency.DependencyType;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.Task.FIELD;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/**************** Draws calendar shading, task shapes, dependencies, and deadlines ***************/
/*************************************************************************************************/

class GanttRenderer
{
  private static final double       SUMMARY_BAND_HEIGHT          = 3.0; // height of a summary's horizontal band
  private static final double       DEPENDENCY_CLEARANCE         = 6.0; // minimum space outside each attachment
  private static final int          DEPENDENCY_ARROW_HALF_HEIGHT = 2;   // maximum pixels above or below the shaft

  private final Plan                m_plan;                             // plan owning this view's task rows and calendar
  private final TasksView           m_view;                             // task data and visible table row geometry
  private final GanttScale          m_scale;                            // horizontal date-time scaling
  private final GanttAllocationView m_allocations;                      // allocation profiles for this view

  // retain off-screen geometry so a dependency can cross the viewport without either bar on screen
  record TaskBar( Task task, double x, double y, double width, double height, double rowTop, double rowBottom,
      boolean summary, boolean milestone )
  {
    /*************************************** attachmentY *****************************************/
    double attachmentY()
    {
      double bandHeight = summary ? summaryBandHeight( width, height ) : height;
      return Math.floor( y + bandHeight / 2.0 ) + 0.5;
    }
  }

  /**************************************** constructor ******************************************/
  public GanttRenderer( TasksView view, GanttScale scale )
  {
    // keep the table and plan together because queued draws can outlive context replacement
    m_plan = ( (PlanContext) view.getData().getUserData() ).getPlan();
    m_view = view;
    m_scale = scale;
    m_allocations = new GanttAllocationView( m_plan, m_scale );
  }

  /********************************************* draw ********************************************/
  public void draw( GraphicsContext gc, double width, double height, double plotTop, boolean nonWorkingDaysVisible,
      boolean allocationHeightVisible )
  {
    // repaint the background before bars so edits and scrolling leave no old shapes
    gc.save();
    try
    {
      gc.setFill( Gantt.GANTT_BACKGROUND );
      gc.fillRect( 0, 0, width, height );
      if ( nonWorkingDaysVisible )
        shadeNonWorking( gc, (int) Math.ceil( width ), height );

      // table headers may be resized or zoomed independently of the timeline headers
      double top = Math.max( 0.0, m_view.getHeaderHeight() - plotTop );
      double bottom = Math.min( height, m_view.getCanvas().getHeight() - plotTop );
      if ( bottom > top )
      {
        // clip arrows and partially visible bars to the same table body boundaries
        gc.beginPath();
        gc.rect( 0, top, width, bottom - top );
        gc.clip();

        var bars = layoutTasks( plotTop );
        drawDependencies( gc, bars, width, top, bottom );
        drawTasks( gc, bars, width, top, bottom, allocationHeightVisible );
        drawDeadlines( gc, width, top, bottom, plotTop );
      }
    }
    finally
    {
      gc.restore();
    }
  }

  /*************************************** shadeNonWorking ***************************************/
  private void shadeNonWorking( GraphicsContext gc, int width, double height )
  {
    // shade whole non-working days using the current project calendar and its exceptions
    Calendar calendar = m_plan.getDefaultCalendar();
    if ( calendar == null )
      return;

    Date date = m_scale.datetime( -1 ).getDate();
    int endEpoch = m_scale.datetime( width ).getDate().getEpochDay();

    gc.setFill( Gantt.GANTT_NONWORKING );
    do
    {
      // find start of non-working period
      if ( !calendar.isWorking( date ) )
      {
        int startShadeEpoch = date.getEpochDay();

        // find end of non-working period
        do
          date = date.plusDays( 1 );
        while ( date.getEpochDay() <= endEpoch && !calendar.isWorking( date ) );

        // if width at least 1 pixel shade non-working period
        long shadeWidth = ( date.getEpochDay() - startShadeEpoch ) * Time.MILLIS_PER_DAY / m_scale.getMsPP();
        if ( shadeWidth > 0L )
        {
          int xe = m_scale.x( DateTime.of( date, Time.MIN_VALUE ) );
          gc.fillRect( xe - shadeWidth, 0, shadeWidth, height );
        }
      }

      date = date.plusDays( 1 );
    }
    while ( date.getEpochDay() <= endEpoch );
  }

  /***************************************** layoutTasks *****************************************/
  private List<TaskBar> layoutTasks( double plotTop )
  {
    // map task dates and table row positions to Gantt bars and milestones
    var rows = m_view.getRowsAxis();
    var data = (TasksData) m_view.getData();
    var tasks = m_plan.getTasks();
    var bars = new ArrayList<TaskBar>( rows.getCount() );

    for ( int row = 0; row < rows.getCount(); row++ )
    {
      int rowHeight = rows.getPixelSize( row );

      // resolve the current row mapping on each draw so bars follow reordered tasks
      int dataRow = rows.getDataIndex( row );
      if ( rowHeight <= 4 || dataRow <= 0 || data.getValue( FIELD.Title.ordinal(), dataRow ) == null )
        continue;

      // draw only usable endpoints; an entered start may be visible in the table despite a conflict
      Task task = tasks.get( dataRow );
      DateTime start = task.getDisplayStart();
      DateTime end = task.getDisplayEnd();
      if ( start == null || end == null )
        continue;

      // compare timeline values before scaling, including equivalent 24:00 and next-day 00:00
      long interval = end.toSerialMilliseconds() - start.toSerialMilliseconds();
      boolean summary = data.isSummary( dataRow );
      boolean milestone = interval == 0L;
      if ( interval < 0L || summary && milestone )
        continue;

      // retain off-screen endpoints; painting rejects bars and routes outside the viewport
      int xs = m_scale.x( start );
      int xe = m_scale.x( end );

      // use the taller bar for ordinary tasks while leaving room in short rows
      double y = m_view.getRowStartY( row ) - plotTop;
      double barHeight = Math.min( summary || milestone ? 10 : 11, rowHeight - 4 );

      // retain a visible mark for positive intervals shorter than one pixel
      double barWidth = milestone ? barHeight : Math.max( 1.0, (double) xe - xs );
      double barX = milestone ? xs - barWidth / 2.0 : xs;

      // choose the lower pixel when an ordinary bar is centred between two pixels
      double centredY = y + ( rowHeight - barHeight ) / 2.0;
      double barY = Math.floor( centredY + ( summary ? 0.0 : 0.5 ) );

      // keep diamond tips and their dependency strokes on the same sharp half-pixel centre
      if ( milestone )
        barY = Math.floor( y + rowHeight / 2.0 ) + 0.5 - barHeight / 2.0;
      bars.add( new TaskBar( task, barX, barY, barWidth, barHeight, y, y + rowHeight, summary, milestone ) );
    }
    return bars;
  }

  /*************************************** drawDependencies **************************************/
  private void drawDependencies( GraphicsContext gc, List<TaskBar> bars, double width, double top, double bottom )
  {
    // dependencies retain task objects, so resolve identity without searching model or view indexes per arrow
    var byTask = new IdentityHashMap<Task, TaskBar>( bars.size() );
    for ( var bar : bars )
      byTask.put( bar.task(), bar );

    gc.setFill( Gantt.GANTT_DEPENDENCY );

    // reuse route coordinates rather than allocating a path object for each dependency
    double[] xs = new double[6];
    double[] ys = new double[6];
    for ( var target : bars )
    {
      var predecessors = target.task().getPredecessors();
      if ( predecessors == null )
        continue;

      for ( int index = 0; index < predecessors.size(); index++ )
      {
        var dependency = predecessors.get( index );
        var source = byTask.get( dependency.task );

        // hidden or undated endpoints have no bar; never transfer a child's link to its summary
        if ( source == null || source == target )
          continue;

        int count = routeDependency( source, target, dependency.type, xs, ys );
        double minX = xs[0];
        double maxX = xs[0];
        double minY = ys[0];
        double maxY = ys[0];
        for ( int point = 1; point < count; point++ )
        {
          minX = Math.min( minX, xs[point] );
          maxX = Math.max( maxX, xs[point] );
          minY = Math.min( minY, ys[point] );
          maxY = Math.max( maxY, ys[point] );
        }
        // include shaft and arrowhead height when rejecting routes, including off-screen endpoints
        if ( maxX < -0.5 || minX > width + 0.5 || maxY < top - DEPENDENCY_ARROW_HALF_HEIGHT
            || minY > bottom + DEPENDENCY_ARROW_HALF_HEIGHT )
          continue;

        // fill whole pixels and share the corner pixel between adjoining segments
        for ( int point = 1; point < count; point++ )
        {
          if ( ys[point] == ys[point - 1] )
          {
            double left = Math.max( 0.0, Math.floor( Math.min( xs[point - 1], xs[point] ) ) );
            double right = Math.min( Math.ceil( width ), Math.ceil( Math.max( xs[point - 1], xs[point] ) ) );
            if ( right > left )
              gc.fillRect( left, Math.floor( ys[point] ), right - left, 1.0 );
          }
          else
          {
            double upper = Math.floor( Math.min( ys[point - 1], ys[point] ) );
            double lower = Math.ceil( Math.max( ys[point - 1], ys[point] ) );
            gc.fillRect( Math.floor( xs[point] ), upper, 1.0, lower - upper );
          }
        }

        // clipping must not create an arrowhead at a viewport edge in place of the real target
        double x = xs[count - 1];
        double y = ys[count - 1];
        if ( x >= 0.0 && x < width && y >= top && y < bottom )
          drawArrowhead( gc, x, y, Math.signum( x - xs[count - 2] ), target.rowBottom() - target.rowTop() );
      }
    }
  }

  /*************************************** routeDependency ***************************************/
  static int routeDependency( TaskBar source, TaskBar target, DependencyType type, double[] xs, double[] ys )
  {
    // route between the specified ends of the source and target bars
    boolean sourceStart = type == DependencyType.SS || type == DependencyType.SF;
    boolean targetStart = type == DependencyType.FS || type == DependencyType.SS;
    double sourceX = source.x() + ( sourceStart ? 0.0 : source.width() );
    double targetX = target.x() + ( targetStart ? 0.0 : target.width() );
    double sourceY = source.attachmentY();
    double targetY = target.attachmentY();

    // put lanes at pixel centres while preserving at least the requested clearance
    double sourceOutside = sourceX + ( sourceStart ? -1.0 : 1.0 ) * ( DEPENDENCY_CLEARANCE + 0.5 );
    double targetOutside = targetX + ( targetStart ? -1.0 : 1.0 ) * ( DEPENDENCY_CLEARANCE + 0.5 );
    xs[0] = sourceX;
    ys[0] = sourceY;

    double lane;
    if ( sourceStart == targetStart )
      lane = sourceStart ? Math.min( sourceOutside, targetOutside ) : Math.max( sourceOutside, targetOutside );
    else if ( sourceStart ? targetOutside <= sourceOutside : sourceOutside <= targetOutside )
      lane = Math.floor( ( sourceOutside + targetOutside ) / 2.0 ) + 0.5;
    else
    {
      // overlapping or reversed bars need a horizontal crossing outside the source row's bar
      double gutter = Math.floor( target.rowTop() > source.rowTop() ? source.rowBottom() : source.rowTop() ) + 0.5;
      xs[1] = sourceOutside;
      ys[1] = sourceY;
      xs[2] = sourceOutside;
      ys[2] = gutter;
      xs[3] = targetOutside;
      ys[3] = gutter;
      xs[4] = targetOutside;
      ys[4] = targetY;
      xs[5] = targetX;
      ys[5] = targetY;
      return 6;
    }

    xs[1] = lane;
    ys[1] = sourceY;
    xs[2] = lane;
    ys[2] = targetY;
    xs[3] = targetX;
    ys[3] = targetY;
    return 4;
  }

  /**************************************** drawArrowhead ****************************************/
  private void drawArrowhead( GraphicsContext gc, double x, double y, double direction, double rowHeight )
  {
    // widen each column by one pixel above and below the shaft for 45-degree edges
    int halfHeight = Math.min( DEPENDENCY_ARROW_HALF_HEIGHT, (int) ( ( rowHeight - 5.0 ) / 2.0 ) );
    double tip = direction > 0.0 ? Math.ceil( x ) - 1.0 : Math.floor( x );
    double centre = Math.floor( y );
    for ( int column = 0; column <= halfHeight; column++ )
      gc.fillRect( tip - direction * column, centre - column, 1, column * 2 + 1 );
  }

  /****************************************** drawTasks ******************************************/
  private void drawTasks( GraphicsContext gc, List<TaskBar> bars, double width, double top, double bottom,
      boolean allocationHeightVisible )
  {
    // use height profiles only when the whole schedule has current allocation measurements
    boolean showProfiles = allocationHeightVisible && !m_plan.isScheduleOutOfDate()
        && m_plan.getScheduleOutcome() == ScheduleOutcome.COMPLETE && m_plan.hasAllocationResults();
    m_allocations.refresh( showProfiles );

    for ( var bar : bars )
    {
      if ( bar.rowTop() >= bottom )
        break;
      if ( bar.rowBottom() <= top || bar.x() >= width || bar.x() + bar.width() < 0.0 )
        continue;

      if ( bar.summary() )
        drawSummaryBar( gc, bar.x(), bar.y(), bar.width(), bar.height() );
      else if ( bar.milestone() )
        drawMilestone( gc, bar.x(), bar.y(), bar.height() );
      else if ( showProfiles && bar.task().getValue( FIELD.Resources.ordinal() ) != null )
        drawAllocationBar( gc, bar, width );
      else
        drawTaskBar( gc, bar.x(), bar.y(), bar.width(), bar.height() );
    }
  }

  /**************************************** drawTaskBar ******************************************/
  private void drawTaskBar( GraphicsContext gc, double x, double y, double width, double height )
  {
    gc.setFill( Gantt.GANTT_TASK_FILL );
    gc.setStroke( Gantt.GANTT_TASK_EDGE );
    gc.setLineWidth( 1.0 );
    gc.fillRect( x, y, width, height );
    gc.strokeRect( x + 0.5, y + 0.5, width - 1.0, height - 1.0 );
  }

  /************************************** drawAllocationBar **************************************/
  private void drawAllocationBar( GraphicsContext gc, TaskBar bar, double width )
  {
    // centre the measured steps in the existing task geometry and retain the scheduled span through gaps
    int barStart = (int) bar.x();
    int barEnd = (int) ( bar.x() + bar.width() );
    int plotEnd = (int) width;
    int centre = (int) Math.floor( bar.attachmentY() );
    var profile = m_allocations.profile( bar.task(), barStart, barEnd, width );

    // align fills and one-pixel edges to the same whole-pixel bounds as the normal rectangle
    int fullHeight = (int) bar.height();
    int barTop = (int) bar.y();
    int parity = fullHeight % 2;
    int previousEnd = Integer.MIN_VALUE;
    int previousTop = 0;
    int previousBottom = 0;
    for ( var span : profile.spans() )
    {
      int start = (int) span.start();
      int end = (int) span.end();
      if ( end <= start )
        continue;

      // matching parity leaves an equal whole-pixel inset on either side of the centreline
      double scaledHeight = fullHeight * ( span.quantity() / profile.peak() );
      int height = Math.max( 2 - parity, 2 * (int) Math.round( ( scaledHeight - parity ) / 2.0 ) + parity );
      int top = barTop + ( fullHeight - height ) / 2;
      int bottom = top + height;
      gc.setFill( Gantt.GANTT_TASK_FILL );
      gc.fillRect( start, top, end - start, height );

      gc.setFill( Gantt.GANTT_TASK_EDGE );
      gc.fillRect( start, top, end - start, 1 );
      gc.fillRect( start, bottom - 1, end - start, 1 );
      if ( start == previousEnd )
      {
        // overlap the shorter outline by one row so the horizontal and vertical edges meet
        if ( top != previousTop )
        {
          int x = top < previousTop ? start : start - 1;
          int upper = Math.min( top, previousTop );
          int lower = Math.max( bottom, previousBottom );
          int edgeHeight = Math.abs( top - previousTop ) + 1;
          gc.fillRect( x, upper, 1, edgeHeight );
          gc.fillRect( x, lower - edgeHeight, 1, edgeHeight );
        }
      }
      else
      {
        if ( previousEnd > 0 )
          gc.fillRect( previousEnd - 1, previousTop, 1, previousBottom - previousTop );
        drawAllocationGap( gc, barStart, Math.max( barStart, previousEnd ), start, centre, plotEnd,
            previousEnd != Integer.MIN_VALUE, true );
        gc.fillRect( start, top, 1, height );
      }

      previousEnd = end;
      previousTop = top;
      previousBottom = bottom;
    }

    if ( previousEnd > 0 )
      gc.fillRect( previousEnd - 1, previousTop, 1, previousBottom - previousTop );
    drawAllocationGap( gc, barStart, Math.max( barStart, previousEnd ), barEnd, centre, plotEnd,
        previousEnd != Integer.MIN_VALUE, false );
  }

  /************************************** drawAllocationGap **************************************/
  private void drawAllocationGap( GraphicsContext gc, int barStart, int start, int end, int y, int plotEnd,
      boolean joinLeft, boolean joinRight )
  {
    // locate the first and last task-anchored dashes before clipping to the viewport
    if ( end <= start || end <= 0 || start >= plotEnd )
      return;

    long firstDash = (long) start - Math.floorMod( (long) start - barStart, 4L );
    if ( firstDash + 2 <= start )
      firstDash += 4;
    long last = (long) end - 1;
    long lastDash = last - Math.floorMod( last - barStart, 4L );

    gc.setFill( Gantt.GANTT_TASK_EDGE );
    if ( firstDash > lastDash || joinLeft && joinRight && firstDash == lastDash )
    {
      // a short gap shares at most one dash; reserve only the pixels required by its outlines
      if ( joinLeft )
        drawAllocationDash( gc, start, (long) start + 1, y, plotEnd );
      if ( joinRight && ( !joinLeft || last > start ) )
        drawAllocationDash( gc, last, end, y, plotEnd );
      return;
    }

    // slide the nearest dash against each outline using the same number of filled pixels
    if ( joinLeft )
    {
      long length = Math.min( end, firstDash + 2 ) - Math.max( start, firstDash );
      drawAllocationDash( gc, start, start + length, y, plotEnd );
      firstDash += 4;
    }
    if ( joinRight )
    {
      long length = Math.min( end, lastDash + 2 ) - Math.max( start, lastDash );
      drawAllocationDash( gc, end - length, end, y, plotEnd );
      lastDash -= 4;
    }

    // preserve the anchored phase in the rest of the gap, including after horizontal scrolling
    long left = Math.max( 0, start );
    long visibleDash = left - Math.floorMod( left - barStart, 4L );
    for ( long dash = Math.max( firstDash, visibleDash ); dash <= lastDash && dash < plotEnd; dash += 4 )
      drawAllocationDash( gc, Math.max( start, dash ), Math.min( end, dash + 2 ), y, plotEnd );
  }

  /************************************* drawAllocationDash *************************************/
  private void drawAllocationDash( GraphicsContext gc, long start, long end, int y, int plotEnd )
  {
    // draw only whole visible pixels, with flat ends at the clipped bounds
    long left = Math.max( 0, start );
    long right = Math.min( plotEnd, end );
    if ( left < right )
      gc.fillRect( left, y, right - left, 1 );
  }

  /**************************************** drawMilestone ****************************************/
  private void drawMilestone( GraphicsContext gc, double x, double y, double size )
  {
    // fill the diamond with symmetric rows of whole pixels around the dependency centreline
    int span = (int) size;
    int halfRows = ( span - 1 ) / 2;
    double centreY = Math.floor( y + size / 2.0 );

    // round odd-width diamonds onto the pixel column at the milestone date
    double left = Math.round( x );
    gc.setFill( Gantt.GANTT_MILESTONE );
    for ( int offset = -halfRows; offset <= halfRows; offset++ )
    {
      int inset = Math.abs( offset );
      gc.fillRect( left + inset, centreY + offset, span - inset * 2, 1 );
    }
  }

  /**************************************** drawDeadlines ****************************************/
  private void drawDeadlines( GraphicsContext gc, double width, double top, double bottom, double plotTop )
  {
    // draw each visible deadline as a whole-pixel stem and downward arrowhead
    var rows = m_view.getRowsAxis();
    var data = (TasksData) m_view.getData();
    int first = Math.max( 0, m_view.getRowIndex( (int) Math.ceil( top + plotTop ) ) );
    int last = Math.min( rows.getCount() - 1, m_view.getRowIndex( (int) Math.ceil( bottom + plotTop ) ) );

    // paint deadlines last so a coincident task cannot hide the marker
    gc.setFill( Gantt.GANTT_DEADLINE );
    for ( int row = first; row <= last; row++ )
    {
      int rowHeight = rows.getPixelSize( row );
      int dataRow = rows.getDataIndex( row );
      if ( rowHeight <= 4 || dataRow <= 0 || data.getValue( FIELD.Title.ordinal(), dataRow ) == null )
        continue;

      // deadlines do not require task dates and never take part in dependency routing
      if ( !( data.getValue( FIELD.Deadline.ordinal(), dataRow ) instanceof DateTime deadline ) )
        continue;

      int size = Math.min( 10, rowHeight - 4 );
      int headHeight = Math.min( 3, ( size + 1 ) / 2 );
      double x = m_scale.x( deadline );
      if ( x + headHeight <= 0.0 || x - headHeight + 1 >= width )
        continue;

      double y = Math.floor( m_view.getRowStartY( row ) - plotTop + ( rowHeight - size ) / 2.0 ) + 1.0;
      int stemHeight = size - headHeight;
      gc.fillRect( x, y, 1, stemHeight );
      for ( int inset = headHeight - 1; inset >= 0; inset-- )
        gc.fillRect( x - inset, y + size - 1 - inset, inset * 2 + 1, 1 );
    }
  }

  /*************************************** drawSummaryBar ****************************************/
  private void drawSummaryBar( GraphicsContext gc, double x, double y, double width, double height )
  {
    // draw the summary band and its tapered end caps with whole pixels
    gc.setFill( Gantt.GANTT_SUMMARY );
    double bandHeight = summaryBandHeight( width, height );
    gc.fillRect( x, y, width, bandHeight );

    // keep compact intervals solid when there is no room for distinct end markers
    if ( bandHeight == height )
      return;

    int capSize = (int) Math.min( 5.0, Math.min( width / 2.0, height - bandHeight ) );

    // narrow each row by one pixel for a 45-degree edge rooted at the true interval boundary
    for ( int row = 0; row < capSize; row++ )
    {
      int span = capSize - row;
      double capY = y + bandHeight + row;
      gc.fillRect( x, capY, span, 1 );
      gc.fillRect( x + width - span, capY, span, 1 );
    }
  }

  /************************************** summaryBandHeight **************************************/
  private static double summaryBandHeight( double width, double height )
  {
    // use the same band for drawing and attachment, including the compact rectangle fallback
    return width < 4.0 || height < 5.0 ? height : SUMMARY_BAND_HEIGHT;
  }
}
