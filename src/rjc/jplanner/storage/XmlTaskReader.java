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

package rjc.jplanner.storage;

import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.resources.Resources;
import rjc.jplanner.plan.tasks.Predecessors;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.Task.FIELD;
import rjc.jplanner.plan.tasks.TaskResources;
import rjc.jplanner.plan.tasks.Tasks;
import rjc.jplanner.plan.tasks.TaskType;
import rjc.jplanner.storage.PlanLoadReport.SavedAttribute;
import rjc.jplanner.storage.XmlTraversal.SavedRecord;
import rjc.table.Utils;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/*********************** Loading task rows and references from tasks-data ***********************/
/*************************************************************************************************/

final class XmlTaskReader
{
  private static final String                 SECTION     = XmlLabels.XML_TASK_DATA; // section for task diagnostics

  private final ArrayList<SavedAttribute>     m_counts    = new ArrayList<>();       // declared extents in source order
  private final HashMap<Integer, SavedRecord> m_rows      = new HashMap<>();         // complete records by saved row
  private final HashMap<Integer, Integer>     m_conflicts = new HashMap<>();         // ambiguous rows and possible outline levels
  private int                                 m_extent    = 1;                       // minimum extent containing saved row positions
  private boolean                             m_unplacedRow;                         // a saved task ID had no usable position

  // task identity and role information needed to bind references and retained results
  record Outline( PlanLoadReport report, BitSet excludedRows, BitSet incompleteAncestors, boolean usable,
      boolean changedInputs )
  {
  }

  /******************************************** read *********************************************/
  void read( XMLStreamReader xml, PlanLoadReport report ) throws XMLStreamException
  {
    // stage complete records before allocating rows or interpreting the outline
    String namespace = xml.getNamespaceURI();
    var header = XmlTraversal.snapshot( xml, report, SECTION, null );
    for ( var field : header.fields().keySet() )
      if ( !XmlLabels.XML_COUNT.equals( field ) )
        report.record( header.field( field ), SECTION, null, field, "Unsupported attribute", "Skipped the attribute" );
    m_counts.add( header.field( XmlLabels.XML_COUNT ) );

    while ( xml.hasNext() )
    {
      xml.next();
      if ( xml.isEndElement() )
        return;
      if ( !xml.isStartElement() )
      {
        report.unexpectedText( xml, SECTION, null );
        continue;
      }
      if ( XmlTraversal.skipForeignElement( xml, namespace, report, SECTION, null ) )
        continue;
      if ( XmlLabels.XML_TASK.equals( xml.getLocalName() ) )
        readRow( xml, report );
      else
      {
        report.unsupportedElement( xml, SECTION, null );
        XmlTraversal.skipElement( xml );
      }
    }
    throw new XMLStreamException( "Failed to find end of task data", xml.getLocation() );
  }

  /******************************************* readRow ********************************************/
  private void readRow( XMLStreamReader xml, PlanLoadReport report ) throws XMLStreamException
  {
    // commit the row only when its closing tag has been read
    var saved = XmlTraversal.snapshot( xml, report, SECTION, null );
    String text = saved.fields().get( XmlLabels.XML_ID );
    XmlTraversal.skipChildren( xml, report, SECTION, text );

    int id;
    try
    {
      id = XmlTraversal.nonNegativeId( text, "Task ID" );
      if ( id >= Tasks.MAX_SAVED_ROWS )
        throw new IllegalArgumentException( "Task ID exceeds the supported row limit" );
    }
    catch ( IllegalArgumentException failure )
    {
      m_unplacedRow = true;
      report.record( saved.describe(), SECTION, text, XmlLabels.XML_ID, failure.getMessage(), "Excluded the task" );
      return;
    }

    m_extent = Math.max( m_extent, id + 1 );
    var previous = m_rows.putIfAbsent( id, saved );
    if ( previous == null )
      return;

    if ( !m_conflicts.containsKey( id ) && previous.fields().equals( saved.fields() ) )
    {
      report.record( saved.describe(), SECTION, text, XmlLabels.XML_ID, "Repeated identical task definition",
          "Kept one definition" );
      return;
    }

    String reason = "Conflicting definitions for task ID " + id;
    if ( !m_conflicts.containsKey( id ) )
    {
      m_conflicts.put( id, indent( previous ) );
      report.record( previous.describe(), SECTION, Integer.toString( id ), XmlLabels.XML_ID, reason,
          "Excluded the task and kept its row blank" );
    }

    // either definition could describe a missing descendant of the preceding branch
    int previousIndent = m_conflicts.get( id );
    int savedIndent = indent( saved );
    m_conflicts.put( id, previousIndent < 0 || savedIndent < 0 ? -1 : Math.max( previousIndent, savedIndent ) );
    report.record( saved.describe(), SECTION, text, XmlLabels.XML_ID, reason,
        "Excluded the task and kept its row blank" );
  }

  /****************************************** hasSection ******************************************/
  boolean hasSection()
  {
    // distinguish missing task data from a section with an invalid count
    return !m_counts.isEmpty();
  }

  /******************************************* extent *********************************************/
  private int extent( PlanLoadReport report )
  {
    // preserve declared sparse slots and extend the table to fit valid saved IDs
    int extent = m_extent;
    for ( var saved : m_counts )
    {
      int count = count( saved );
      if ( count > 0 && count <= Tasks.MAX_SAVED_ROWS )
        extent = Math.max( extent, count );
    }

    for ( var saved : m_counts )
      if ( count( saved ) != extent )
        report.record( saved, SECTION, null, XmlLabels.XML_COUNT,
            "Saved count is invalid or does not contain all saved rows", "Used " + extent + " task rows" );
    if ( m_counts.size() > 1 )
      report.record( m_counts.getLast(), SECTION, null, XmlLabels.XML_COUNT, "Multiple task sections",
          "Combined the saved rows into one task table" );
    return extent;
  }

  /******************************************** count *********************************************/
  private static int count( SavedAttribute saved )
  {
    // use zero for a missing or unreadable extent, which cannot include project row zero
    try
    {
      return Integer.parseInt( saved.value() );
    }
    catch ( NumberFormatException failure )
    {
      return 0;
    }
  }

  /******************************************** indent ********************************************/
  private static int indent( SavedRecord saved )
  {
    // an omitted indentation is the legacy top-level default
    String text = saved.fields().get( XmlLabels.XML_INDENT );
    if ( text == null )
      return 0;
    try
    {
      return Integer.parseInt( text );
    }
    catch ( NumberFormatException failure )
    {
      return -1;
    }
  }

  /******************************************* resolve ********************************************/
  Outline resolve( Tasks tasks, boolean incompleteSection )
  {
    // establish outline roles from saved row order before binding any task references
    var report = new PlanLoadReport();
    int extent = extent( report );
    var excluded = new BitSet();
    var incomplete = new BitSet();
    int[] indents = new int[extent];
    int[] ancestors = new int[extent];
    boolean usable = false;
    boolean changed = m_unplacedRow;
    if ( m_unplacedRow )
      incomplete.set( 0 );

    tasks.clear();
    tasks.ensureCapacity( extent );
    int depth = 0;
    for ( int id = 0; id < extent; id++ )
    {
      var task = new Task();
      tasks.add( task );
      var saved = m_rows.get( id );
      if ( saved == null )
      {
        // an unread row could change the parent of a later committed task, even when IDs arrived out of order
        if ( incompleteSection && id != 0 )
          depth = 0;
        continue;
      }

      Integer conflictingIndent = m_conflicts.get( id );
      int level = conflictingIndent == null ? indent( saved ) : conflictingIndent;
      String title = Utils.clean( saved.fields().get( XmlLabels.XML_TITLE ) );
      if ( conflictingIndent == null && id > 0 && level == 0 && title.isEmpty()
          && saved.fields().keySet().stream().allMatch( field -> field.equals( XmlLabels.XML_ID )
              || field.equals( XmlLabels.XML_INDENT ) || field.equals( XmlLabels.XML_TITLE ) ) )
        continue; // an explicit blank row, like an omitted row, leaves the ancestor chain intact

      String reason = null;
      if ( level < 0 || id == 0 && level != 0 )
        reason = "Invalid indentation for task " + id;
      else if ( level > depth )
        reason = "The saved indentation " + level + " has no established parent";
      else if ( id > 0 && title.isEmpty() )
        reason = "The task has no usable title";

      if ( conflictingIndent != null || reason != null )
      {
        if ( reason != null && conflictingIndent == null )
          report.record( saved.describe(), SECTION, Integer.toString( id ),
              id > 0 && title.isEmpty() && level >= 0 && level <= depth ? XmlLabels.XML_TITLE : XmlLabels.XML_INDENT,
              reason, "Excluded the task from the outline and kept its row blank" );
        excluded.set( id );
        incomplete.set( 0 );

        // descendants of a corrupt row cannot be attached to a preceding sibling by mistake
        int possibleParents = level < 0 ? depth : Math.min( level, depth );
        for ( int parent = 0; parent < possibleParents; parent++ )
          incomplete.set( ancestors[parent] );
        depth = 0;
        changed = true;
        continue;
      }

      usable = true;
      if ( id != 0 )
      {
        indents[id] = level;
        ancestors[level] = id;
        depth = level + 1;
      }
      changed |= decodeFields( task, id, saved, report );
    }

    if ( !m_rows.containsKey( 0 ) || excluded.get( 0 ) )
      report.record( m_counts.getFirst(), SECTION, "0", XmlLabels.XML_ID, "No usable project row was saved",
          "Supplied a blank project row" );
    tasks.setIndents( indents );
    return new Outline( report, excluded, incomplete, usable, changed );
  }

  /**************************************** decodeFields ******************************************/
  private static boolean decodeFields( Task task, int id, SavedRecord saved, PlanLoadReport report )
  {
    // validate independent scalar fields on the task and leave references for bulk resolution
    boolean changed = false;
    String recordId = Integer.toString( id );
    for ( var entry : saved.fields().entrySet() )
    {
      String name = entry.getKey();
      FIELD field = switch ( name )
      {
        case XmlLabels.XML_TITLE -> FIELD.Title;
        case XmlLabels.XML_TYPE -> FIELD.Type;
        case XmlLabels.XML_DURATION -> FIELD.Duration;
        case XmlLabels.XML_WORK -> FIELD.Work;
        case XmlLabels.XML_PRIORITY -> FIELD.Priority;
        case XmlLabels.XML_START -> FIELD.Start;
        case XmlLabels.XML_END -> FIELD.End;
        case XmlLabels.XML_DEADLINE -> FIELD.Deadline;
        case XmlLabels.XML_ROUNDING -> FIELD.Rounding;
        case XmlLabels.XML_COMMENT -> FIELD.Comment;
        default -> null;
      };

      String value = entry.getValue();
      if ( field == null )
      {
        switch ( name )
        {
          case XmlLabels.XML_ID, XmlLabels.XML_INDENT, XmlLabels.XML_PREDS, XmlLabels.XML_RESOURCES -> {
          }
          default -> report.record( saved.field( name ), SECTION, recordId, name, "Unsupported attribute",
              "Skipped the attribute" );
        }
        continue;
      }

      String failure;
      try
      {
        Object decoded = switch ( field )
        {
          case Title -> Utils.clean( value ).isEmpty() ? null : value;
          case Type -> TaskType.valueOf( value );
          case Duration, Work, Rounding -> TimeSpan.parse( value );
          case Priority -> Integer.parseInt( value );
          case Start, End, Deadline -> DateTime.parse( value );
          default -> value;
        };
        failure = task.setValue( field.ordinal(), decoded, true );
      }
      catch ( IllegalArgumentException | DateTimeException | ArithmeticException rejected )
      {
        failure = rejected.getMessage();
      }

      if ( failure != null )
      {
        Object retained = task.getValue( field.ordinal() );
        report.record( saved.field( name ), SECTION, recordId, name, failure,
            retained == null ? "Left the field unset" : "Used '" + retained + "'" );
        changed = true;
      }
      else if ( field == FIELD.Title && !value.equals( task.getValue( field.ordinal() ) ) )
        report.record( saved.field( name ), SECTION, recordId, name, "Task title required cleaning",
            task.isBlank() ? "Left the title unset" : "Used '" + task.getValue( field.ordinal() ) + "'" );
    }
    return changed;
  }

  /*************************************** applyReferences ***************************************/
  boolean applyReferences( Tasks tasks, Outline outline, Resources resources, XmlResourceReader.Recovery recovery,
      PlanLoadReport report )
  {
    // resolve links against the established outline and assignments against the final resource identities
    var hierarchy = tasks.buildHierarchy();
    var staged = new Predecessors[tasks.size()];
    boolean changed = false;
    boolean hasLinks = false;
    for ( int id = 0; id < tasks.size(); id++ )
    {
      var saved = m_rows.get( id );
      var task = tasks.get( id );
      if ( saved == null || outline.excludedRows().get( id ) || id != 0 && task.isBlank() )
        continue;

      String recordId = Integer.toString( id );
      var preds = saved.field( XmlLabels.XML_PREDS );
      int before = report.diagnostics().size();
      int target = id;
      staged[id] = Predecessors.parse( preds.value(), tasks, row ->
      {
        // validate against the recovered outline before admitting links to the cycle check
        if ( outline.excludedRows().get( row ) )
          throw new IllegalArgumentException(
              "Saved task " + row + ( m_conflicts.containsKey( row ) ? " has conflicting definitions"
                  : " has an unresolved outline position" ) );
        hierarchy.checkDependencyEndpoints( row, target );
      }, ( token, reason ) -> rejectReference( report, recordId, XmlLabels.XML_PREDS, preds, token, reason ) );
      changed |= before != report.diagnostics().size();
      hasLinks |= staged[id] != null;

      var assigned = saved.field( XmlLabels.XML_RESOURCES );
      before = report.diagnostics().size();
      var assignments = TaskResources.parse( assigned.value(), resources, recovery.ambiguousTags(),
          ( token, reason ) -> rejectReference( report, recordId, XmlLabels.XML_RESOURCES, assigned, token, reason ) );
      task.setValue( FIELD.Resources.ordinal(), assignments, true );
      if ( id != 0 && !hierarchy.hasChildren( id ) )
      {
        changed |= before != report.diagnostics().size();
        if ( assignments != null && !recovery.changedResources().isEmpty() )
          for ( var assignment : assignments.assignments() )
            changed |= resources.findByTag( assignment.tag() ).stream()
                .anyMatch( recovery.changedResources()::contains );
      }
    }

    int before = report.diagnostics().size();
    if ( hasLinks )
      tasks.installPredecessors( staged, ( row, dependency ) ->
      {
        var preds = m_rows.get( row ).field( XmlLabels.XML_PREDS );
        // keep the saved field and identify the cycle-closing link within it
        var text = new StringBuilder();
        dependency.appendTo( text, tasks.indexOf( dependency.task ), true );
        report.record( preds, SECTION, row.toString(), XmlLabels.XML_PREDS, "Link '" + text + "' closes a cycle",
            "Omitted the predecessor link" );
      } );

    return changed || report.diagnostics().size() != before;
  }

  /*************************************** rejectReference ***************************************/
  private static void rejectReference( PlanLoadReport report, String row, String field, SavedAttribute source,
      String token, String reason )
  {
    // identify the rejected token at its saved task location
    var saved = new SavedAttribute( token, source.line(), source.column() );
    report.record( saved, SECTION, row, field, reason,
        XmlLabels.XML_PREDS.equals( field ) ? "Omitted the predecessor link" : "Omitted the resource assignment" );
  }
}
